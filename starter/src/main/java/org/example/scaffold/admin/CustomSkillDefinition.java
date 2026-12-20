package org.example.scaffold.admin;

/**
 * 管理后台自定义技能定义：一段可直接交给模型的 Markdown 指令。
 *
 * <p>与内置技能（classpath {@code skills/} 目录）同名时，运行时以数据库版本覆盖内置版本，
 * 便于在不动代码的前提下改写技能内容。
 *
 * @param name        技能名称
 * @param description 技能描述（决定模型何时加载该技能）
 * @param content     技能正文（Markdown）
 * @param enabled     是否挂载
 * @param updatedAt   最后更新时间（epoch 毫秒）
 */
public record CustomSkillDefinition(
        String name,
        String description,
        String content,
        boolean enabled,
        long updatedAt) {
}
