/**
 * 文件作用：实现语义检索的计算与结果组装，并提供索引状态统计和全量重建的触发逻辑。
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. search() 先做边界校验：topK 必须落在 1~20，query 去空白后不能为空，否则抛 PARAM_INVALID；随后查出当前用户未删除且 indexStatus=INDEXED 的笔记（只取 noteId/title/indexStatus），
 *    没有已索引笔记时直接返回空结果，不再调用 embedding 也不查分块表；有笔记时才把查询文本向量化并校验返回单条有效向量。
 * 2. 分块查询只按 note_id IN (已索引笔记 id) 读取，且只 select 打分与组装结果需要的 chunkId/userId/noteId/heading/content/embedding 列，避免把整张分块表（含无关笔记、模型与时间字段）载入内存；
 *    逐块仍跳过非本人、笔记未命中或向量缺失/长度不一致的数据，用余弦相似度算分，异常解析仅 warn 跳过；最后按 score 倒序截取 topK。
 * 3. settings() 统计该用户笔记总数与 PENDING/PROCESSING/INDEXED/FAILED 各状态数量，并带上 provider、baseUrl、model、dimension 供前端展示。
 * 4. reindex() 标注 @Transactional，把该用户全部未删除笔记状态批量置为 PENDING（用 setSql("updated_at = updated_at") 避免误触发时间更新）后发布 NoteReindexAllEvent 异步重建，返回待重建数量。
 * 5. activeNotes() 统一以 userId + isDeleted=false 查询做用户隔离与软删除过滤，cosine() 对维度不等、空向量分别抛异常或返回 0。
 */
package com.campus.notes.rag;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import com.campus.notes.note.Note;
import com.campus.notes.note.NoteMapper;
import com.campus.notes.rag.dto.RagReindexResponse;
import com.campus.notes.rag.dto.RagSearchResponse;
import com.campus.notes.rag.dto.RagSearchResultResponse;
import com.campus.notes.rag.dto.RagSettingsResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RagSearchService {

    private static final Logger log = LoggerFactory.getLogger(RagSearchService.class);
    private static final int MIN_TOP_K = 1;
    private static final int MAX_TOP_K = 20;
    private static final String PENDING = "PENDING";
    private static final String PROCESSING = "PROCESSING";
    private static final String INDEXED = "INDEXED";
    private static final String FAILED = "FAILED";

    private final NoteMapper noteMapper;
    private final NoteChunkMapper noteChunkMapper;
    private final EmbeddingClient embeddingClient;
    private final EmbeddingProperties properties;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    public RagSearchService(NoteMapper noteMapper, NoteChunkMapper noteChunkMapper,
            EmbeddingClient embeddingClient, EmbeddingProperties properties,
            ObjectMapper objectMapper, ApplicationEventPublisher eventPublisher) {
        this.noteMapper = noteMapper;
        this.noteChunkMapper = noteChunkMapper;
        this.embeddingClient = embeddingClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
    }

    // 对当前用户的查询文本做向量化，然后在该用户“未删除且已索引”的笔记分块中计算余弦相似度，按分数倒序返回前 topK 条结果。
    public RagSearchResponse search(Long userId, String query, int topK) {
        // 参数边界校验
        // topK不得超过 20，不得小于 1
        if (topK < MIN_TOP_K || topK > MAX_TOP_K) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }
        // 查询文本不能为空
        String normalizedQuery = query == null ? "" : query.trim();
        if (normalizedQuery.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_INVALID);
        }

        // 先查出当前用户“未删除且已索引（INDEXED）”的笔记，noteId 作为键、笔记作为值
        Map<Long, Note> indexedNotes = indexedNotes(userId);
        // 没有已索引的笔记就直接返回空结果：不必调用 embedding，也不必查询分块表
        if (indexedNotes.isEmpty()) {
            return new RagSearchResponse(List.of());
        }

        // embeddingClient：定义文本向量化的统一抽象，底层其实就是一个接口，具体实现由不同的 embeddingProvider
        // 提供，当前唯一实现是OllamaEmbeddingClient
        // 这里的normalizedQuery是用户输入的查询文本，包装成一个list传入embed
        // 返回值 List<float[]>：列表里的每个 float[] 就是一句文本对应的向量。
        List<float[]> queryEmbeddings = embeddingClient.embed(List.of(normalizedQuery));
        // queryEmbeddings == null：没拿到返回结果。
        // queryEmbeddings.size() != 1：我们明明只传了 1 句话进去，正常应该只返回 1 个向量；如果返回 0 个或多个，说明结果对不上。
        // queryEmbeddings.get(0) == null：第 1 个向量本身是空的。
        if (queryEmbeddings == null || queryEmbeddings.size() != 1
                || queryEmbeddings.get(0) == null) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "语义检索服务返回了无效的查询向量");
        }
        // 取出唯一的向量
        float[] queryVector = queryEmbeddings.get(0);

        // 只读取已索引笔记的分块，且只取打分与组装结果需要的列；向量以 JSON 字符串存储，2560 维约 31 KB/块，整表加载会随笔记数线性膨胀
        List<Long> indexedNoteIds = new ArrayList<>(indexedNotes.keySet());
        List<NoteChunk> chunks = noteChunkMapper.selectList(Wrappers.<NoteChunk>lambdaQuery()
                .select(NoteChunk::getChunkId, NoteChunk::getUserId, NoteChunk::getNoteId,
                        NoteChunk::getHeading, NoteChunk::getContent, NoteChunk::getEmbedding)
                // 查询当前用户对应的笔记块
                .eq(NoteChunk::getUserId, userId)
                // 只取已索引笔记的分块，未索引/其他用户的分块不进入内存
                .in(NoteChunk::getNoteId, indexedNoteIds)
                .orderByAsc(NoteChunk::getNoteId)
                .orderByAsc(NoteChunk::getChunkIndex));
        // 空兜底
        if (chunks == null || chunks.isEmpty()) {
            return new RagSearchResponse(List.of());
        }

        List<RagSearchResultResponse> results = new ArrayList<>();
        for (NoteChunk chunk : chunks) {
            // 再次校验用户iD
            if (!userId.equals(chunk.getUserId())) {
                continue;
            }
            // 判断笔记块是否为空，向量是否为空
            Note note = indexedNotes.get(chunk.getNoteId());
            if (note == null || chunk.getEmbedding() == null) {
                continue;
            }
            // 校验新向量维度和老向量维度是否一致，不一致可能是由于使用了不同版本的模型
            // 维度不一致将无法匹配
            float[] storedVector = readVector(chunk);
            if (storedVector == null || storedVector.length != queryVector.length) {
                continue;
            }
            try {
                // 组装结果
                results.add(new RagSearchResultResponse(
                        note.getNoteId(),
                        note.getTitle(),
                        chunk.getHeading(),
                        chunk.getContent(),
                        // 调用 cosine(queryVector, storedVector) 算出查询词向量和该分块向量的相似度分数（通常越接近 1 表示越相关）
                        cosine(queryVector, storedVector)));
            } catch (IllegalArgumentException ex) {
                log.warn("Skipping malformed embedding for chunk {}", chunk.getChunkId());
            }
        }

        // 按相似度倒序排列并截取前 topK 条
        List<RagSearchResultResponse> topResults = results.stream()
                .sorted(Comparator.comparingDouble(RagSearchResultResponse::score).reversed())
                .limit(topK)
                .toList();
        return new RagSearchResponse(topResults);
    }

    // 查询当前用户有效笔记的索引状态分布，并把当前生效的向量化配置一起打包返回
    public RagSettingsResponse settings(Long userId) {
        List<Note> notes = activeNotes(userId);
        // indexed（INDEXED）：已完成向量化建索引，可参与语义搜索。
        long indexed = 0;
        // pending（PENDING）：等待建索引（比如刚创建笔记、刚修改笔记，或刚触发全量重建 reindex）。
        long pending = 0;
        // processing（PROCESSING）：正在后台异步生成向量并写入分块。
        long processing = 0;
        // failed（FAILED）：向量化失败，请检查模型配置。
        long failed = 0;
        for (Note note : notes) {
            String status = note.getIndexStatus();
            if (INDEXED.equals(status)) {
                indexed++;
            } else if (PENDING.equals(status)) {
                pending++;
            } else if (PROCESSING.equals(status)) {
                processing++;
            } else if (FAILED.equals(status)) {
                failed++;
            }
        }
        return new RagSettingsResponse(
                // 告诉前端当前系统使用的是哪家服务商、接口地址、模型名称以及向量维度，方便用户确认当前生效的配置
                properties.getProvider(),
                properties.getBaseUrl(),
                properties.getModel(),
                properties.getDimension(),
                // 告诉前端一共有多少篇有效笔记，以及已建好、排队中、处理中、失败的各自有多少篇，用于展示进度或提示是否需要重建索引
                notes.size(),
                indexed,
                pending,
                processing,
                failed);
    }

    // 原子事务
    @Transactional
    // 重新索引
    public RagReindexResponse reindex(Long userId) {
        // 获取所有笔记
        List<Note> notes = activeNotes(userId);
        if (notes.isEmpty()) {
            // 如果没有笔记直接返回RagReindexResponse（0）
            return new RagReindexResponse(0);
        }

        // 流式提取笔记iD存到nodeids
        List<Long> noteIds = notes.stream().map(Note::getNoteId).toList();
        Note pending = new Note();
        pending.setIndexStatus(PENDING);
        // Wrappers.<Note>lambdaUpdate() 是 MyBatis-Plus 提供的静态工厂方法，用来创建针对 Note 实体类的Lambda
        // 更新条件构造器（LambdaUpdateWrapper<Note>）。
        // 它的作用是：用 Java 方法引用的方式，拼出 SQL 里的 WHERE 条件和补充的 SET 片段，而不必手写数据库列名字符串。
        noteMapper.update(pending, Wrappers.<Note>lambdaUpdate()
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false)
                .in(Note::getNoteId, noteIds)
                // 固定修改日期不变
                .setSql("updated_at = updated_at"));
        //NoteReindexAllEvent 是一个事件类（Event）通常是一个很轻量的 Java 类或 record，用来携带“发生了什么事”以及“需要哪些必要参数”。
        //它表达的意思是：“某个用户发起了全量重建笔记索引的动作”
        //eventPublisher事务发布类由SPB提供，publishEvent推动广播
        eventPublisher.publishEvent(new NoteReindexAllEvent(userId));
        //返回一个响应数据传输对象，，专门用来把接口处理结果打包返回给调用方（比如 Controller / 前端）。
        return new RagReindexResponse(noteIds.size());
    }

    //计算向量余弦度
    public static double cosine(float[] left, float[] right) {
        //空校验
        if (left == null || right == null || left.length != right.length) {
            throw new IllegalArgumentException("Vectors must be non-null and have equal dimensions");
        }
        //单次循环累加“点积”和“平方和”
        double dot = 0;
        double leftNorm = 0;
        double rightNorm = 0;
        for (int i = 0; i < left.length; i++) {
            dot += (double) left[i] * right[i];
            leftNorm += (double) left[i] * left[i];
            rightNorm += (double) right[i] * right[i];
        }
        //零向量兜底（防止除数为 0）
        if (leftNorm == 0 || rightNorm == 0) {
            return 0;
        }
        //算分母开方并做除法返回结果
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }

    // 查“当前用户已索引的笔记”，只取检索需要的列；SQL 已按 INDEXED 过滤，内存里再筛一次作为兜底；结果不会为 null
    private Map<Long, Note> indexedNotes(Long userId) {
        List<Note> notes = noteMapper.selectList(Wrappers.<Note>lambdaQuery()
                .select(Note::getNoteId, Note::getTitle, Note::getIndexStatus)
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false)
                .eq(Note::getIndexStatus, INDEXED));
        if (notes == null || notes.isEmpty()) {
            return Map.of();
        }
        return notes.stream()
                .filter(note -> INDEXED.equals(note.getIndexStatus()))
                .collect(Collectors.toMap(Note::getNoteId, Function.identity(),
                        (left, right) -> left));
    }

    //查“当前用户的有效笔记”
    private List<Note> activeNotes(Long userId) {
        List<Note> notes = noteMapper.selectList(Wrappers.<Note>lambdaQuery()
                //eq：equal等于
                .eq(Note::getUserId, userId)
                .eq(Note::getIsDeleted, false));
        return notes == null ? List.of() : notes;
    }

    //把数据库里的向量字符串转成 float[] 数组
    private float[] readVector(NoteChunk chunk) {
        try {
            return objectMapper.readValue(chunk.getEmbedding(), float[].class);
        } catch (Exception ex) {
            log.warn("Skipping unreadable embedding for chunk {}", chunk.getChunkId());
            return null;
        }
    }
}
