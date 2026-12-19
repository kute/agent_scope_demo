package org.example.scaffold.model.persistence;

import java.util.Optional;

/**
 * 模型配置持久化接口：单条默认配置（主键固定为 1）的读写。
 */
public interface ModelConfigStore {

    /** 读取默认模型配置；不存在时返回空。 */
    Optional<StoredModelConfig> findDefault();

    /** 保存（存在则覆盖）默认模型配置。 */
    void saveDefault(StoredModelConfig config);

    /** 删除默认模型配置；不存在时静默返回。 */
    void deleteDefault();
}
