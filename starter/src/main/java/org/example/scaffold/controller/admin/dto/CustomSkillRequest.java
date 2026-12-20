package org.example.scaffold.controller.admin.dto;

/**
 * 管理后台自定义技能保存请求。
 *
 * @param name        技能名称（新增时必填；更新时以路径参数为准）
 * @param description 技能描述
 * @param content     技能正文（Markdown）
 * @param enabled     是否挂载
 */
public record CustomSkillRequest(
        String name,
        String description,
        String content,
        Boolean enabled) {
}
