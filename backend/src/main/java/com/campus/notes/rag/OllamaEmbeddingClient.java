/**
 * 文件作用：基于 Ollama /api/embed 接口实现 EmbeddingClient，把文本批量转成 float 向量。Ollama 是一款非常流行的开源工具，用来在你自己的电脑或内网服务器上本地运行大语言模型（LLM）和向量模型（Embedding 模型）。
你可以把它简单理解为：一个“本地 AI 模型运行器 + 后台服务”
 * 所属层次：业务层（Service）
 * 代码逻辑：
 * 1. 构造时用 EmbeddingProperties 的 baseUrl 建 RestClient，连接超时 10 秒、读超时 180 秒（适配本地大模型冷启动）。
 * 2. embed() 空输入直接返回空列表，否则把输入按 MAX_BATCH_SIZE=8 分批 POST /api/embed，顺序拼接各批结果。
 * 3. 对每批响应校验非空且向量条数与本批文本数一致，否则抛 BusinessException(INTERNAL_ERROR)。
 * 4. toVector() 逐条校验维度必须等于配置 dimension、每个分量必须是有限数值，再转 float[]，异常统一转为业务异常而非静默降级。
 * 5. 捕获 RestClientException 并包装成不含服务地址的业务异常（地址只以 debug 日志留在服务端），避免向普通用户泄露内部拓扑。
 */
package com.campus.notes.rag;

import com.campus.notes.common.BusinessException;
import com.campus.notes.common.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class OllamaEmbeddingClient implements EmbeddingClient {

    private static final Logger log = LoggerFactory.getLogger(OllamaEmbeddingClient.class);

    // 最大文本数
    private static final int MAX_BATCH_SIZE = 8;
    // 超时时间
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(180);

    // RestClient：Spring 6 / Spring Boot 3 中现代的声明式/流式风格 HTTP 客户端，充当 Java 后端去调用
    // Ollama HTTP 接口的“发请求工具”
    private final RestClient restClient;
    // 配置
    private final EmbeddingProperties properties;

    // 构造函数
    // RestClient.Builder是rest client内部定义的接口，这种定义方式叫建造者模式，方便选择输入需要的参数
    public OllamaEmbeddingClient(RestClient.Builder restClientBuilder,
            EmbeddingProperties properties) {
        // SimpleClientHttpRequestFactory：JDK 自带基础 HTTP 连接能力的 Spring 适配器，这里用来设置两个超时
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(10));
        requestFactory.setReadTimeout(READ_TIMEOUT);

        this.restClient = restClientBuilder
                .baseUrl(properties.getBaseUrl())// 设置地址
                .requestFactory(requestFactory)// 把刚才设置好的spring适配器传入
                .build();// 正式构建restClient并传入this.restClient
        // 留存配置引用
        this.properties = properties;
    }

    @Override
    // 把一组文本按每批最多 8 条拆分，逐批调用 Ollama 的 /api/embed 接口转成向量，做完校验后按原顺序拼成 List<float[]>
    // 返回。
    public List<float[]> embed(List<String> inputs) {
        // 判空
        if (inputs == null || inputs.isEmpty()) {
            return List.of();
        }

        // 创建一个list存放向量
        List<float[]> embeddings = new ArrayList<>(inputs.size());

        // 逐批处理，每次处理 MAX_BATCH_SIZE 条
        for (int start = 0; start < inputs.size(); start += MAX_BATCH_SIZE) {
            //min函数返回两个数中的最小值
            int end = Math.min(start + MAX_BATCH_SIZE, inputs.size());
            //sublist是截取函数
            List<String> batch = inputs.subList(start, end);

            EmbedResponse response;
            try {
                response = restClient.post()
                        .uri("/api/embed")
                        .body(new EmbedRequest(properties.getModel(), batch))
                        .retrieve()//把前面拼好的方法（POST）、路径（/api/embed）、请求体（EmbedRequest JSON）、超时配置等真正发给 Ollama
                        .body(EmbedResponse.class);//饭序列化成EmbedResponse
            } catch (RestClientException ex) {
                // 服务地址属于内部拓扑信息，不下发到响应里；需要排查时看服务端 debug 日志。
                log.debug("Ollama embedding request failed against {}", properties.getBaseUrl(), ex);
                throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                        "Ollama embedding 服务暂时不可用，请联系管理员检查向量服务配置");
            }
            //校验空和返回数量是否与输入一致
            if (response == null || response.embeddings() == null
                    || response.embeddings().size() != batch.size()) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                        "Ollama 返回的向量数量不合法");
            }
            //逐条转换：把 Ollama 返回的 List<Double> 进行维度、有限数值校验并转成 float[]，再追加进 embeddings。
            //这是 Java record 自动生成的取值方法（accessor method），类似普通类里常见的 getEmbeddings()。
            for (List<Double> vector : response.embeddings()) {
                embeddings.add(toVector(vector));
            }
        }
        return embeddings;
    }

    //校验
    private float[] toVector(List<Double> values) {
        //getDimension:项目配置长度
        if (values == null || values.size() != properties.getDimension()) {
            int actual = values == null ? 0 : values.size();
            throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                    "Ollama 向量维度不匹配：期望 " + properties.getDimension()
                            + "，实际 " + actual);
        }
        float[] vector = new float[values.size()];
        for (int i = 0; i < values.size(); i++) {
            Double value = values.get(i);
            //判断是否为null，是否为有限实数（不是的话后面的计算直接变成无穷大之类的了）
            if (value == null || !Double.isFinite(value)) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR,
                        "Ollama 返回了非数字向量值");
            }
            vector[i] = value.floatValue();
        }
        return vector;
    }

    private record EmbedRequest(String model, List<String> input) {
    }

    private record EmbedResponse(List<List<Double>> embeddings) {
    }
}
