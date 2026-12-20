package org.example.scaffold.admin;

import java.util.List;
import java.util.Optional;

/**
 * 管理后台配置存储：键值对形式保存「系统提示词 / 压缩策略 / 工具与技能启停」等运行时覆盖项。
 *
 * <p>约定：值统一为字符串，复杂结构由 {@link AdminConfigService} 负责 JSON 编解码；
 * 存储层只负责读写与表存在性校验。
 */
public interface AdminConfigStore {

    /**
     * 读取配置值。
     *
     * @param key 配置键
     * @return 配置值；不存在时为空
     */
    Optional<String> find(String key);

    /**
     * 读取全部配置。
     *
     * @return 键值列表
     */
    List<Entry> findAll();

    /**
     * 写入或更新配置值。
     *
     * @param key   配置键
     * @param value 配置值
     */
    void save(String key, String value);

    /**
     * 删除配置项。
     *
     * @param key 配置键
     */
    void delete(String key);

    /**
     * 配置项。
     *
     * @param key       配置键
     * @param value     配置值
     * @param updatedAt 更新时间（epoch 毫秒）
     */
    record Entry(String key, String value, long updatedAt) {
    }
}
