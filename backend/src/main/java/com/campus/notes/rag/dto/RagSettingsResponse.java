/**
 * 文件作用：RAG 设置与索引状态响应体，向前端展示当前向量化配置及各索引状态的笔记统计。
 * 所属层次：数据传输对象（DTO/record）
 * 代码逻辑：
 * 1. provider、model、dimension 取自 EmbeddingProperties 配置项，用于前端展示当前向量服务信息；
 *    baseUrl 仅 ADMIN 可见真实地址，非管理员的响应中恒为空字符串，避免泄露内部服务拓扑。
 * 2. totalNotes 与 indexedNotes、pendingNotes、processingNotes、failedNotes 由 RagSearchService.settings 按当前用户统计。
 * 3. 统计只遍历该用户未删除的笔记，并按 INDEXED、PENDING、PROCESSING、FAILED 四种索引状态分别累加。
 */
package com.campus.notes.rag.dto;

public record RagSettingsResponse(
        String provider,
        String baseUrl,
        String model,
        int dimension,
        long totalNotes,
        long indexedNotes,
        long pendingNotes,
        long processingNotes,
        long failedNotes) {
}
