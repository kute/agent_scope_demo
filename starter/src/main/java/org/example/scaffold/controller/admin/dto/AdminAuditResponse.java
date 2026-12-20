package org.example.scaffold.controller.admin.dto;

import java.util.List;

/**
 * 审计日志读取结果（直接读取应用日志文件，不做结构化落库）。
 *
 * @param file      日志文件路径
 * @param exists    日志文件是否存在
 * @param lines     命中关键字的日志行（按文件顺序，最新的在最后）
 * @param truncated 是否因为行数上限被截断
 */
public record AdminAuditResponse(String file, boolean exists, List<String> lines, boolean truncated) {
}
