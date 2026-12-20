package org.example.scaffold.attachment;

import java.util.Objects;

/**
 * 存储策略返回的对象定位信息：策略名 + 策略内部定位键。
 *
 * <p>{@code key} 的语义由具体策略决定（本地策略为相对根目录的路径），调用方不解析该值，
 * 只在读取/删除时原样回传给同一策略，避免把存储细节泄漏到业务层。
 *
 * @param strategy 存储策略名，必须与写入时的策略一致
 * @param key      策略内部定位键
 * @param size     字节数
 */
public record StoredObject(String strategy, String key, long size) {

    /** 紧凑构造器：校验必填字段。 */
    public StoredObject {
        Objects.requireNonNull(strategy, "strategy 不能为空");
        Objects.requireNonNull(key, "key 不能为空");
        if (size < 0) {
            throw new IllegalArgumentException("size 不能为负数");
        }
    }
}
