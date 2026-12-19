package org.example.scaffold.model.provider;

import io.agentscope.core.model.Model;

/** 模型厂商策略：封装厂商标识、特有校验与客户端构建，新增厂商时实现该接口并标注 {@code @Component}。 */
public interface ModelStrategy {

    /** 返回归一化前的厂商标识，例如 {@code dashscope} 或 {@code openai}。 */
    String provider();

    /** 使用已归一化的参数创建模型客户端。 */
    Model create(String modelName, String baseUrl, boolean stream, String apiKey);

    /** 校验厂商特有配置；无特有约束的策略无需重写。 */
    default void validate(String baseUrl) {
    }
}
