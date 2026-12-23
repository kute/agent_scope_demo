package org.example.scaffold.attachment;

/**
 * 附件存储策略接口：附件字节的落地与读取全部委托给实现，业务层只认 {@link StoredObject}。
 *
 * <p>当前内置实现为 {@link LocalFileAttachmentStorage}（本地文件系统固定目录）与
 * {@link OssAttachmentStorage}（阿里云 OSS 对象存储示例）。
 * 后续要支持 S3、NAS、加密落盘等能力时，只需新增实现并注册为 Spring Bean，
 * 再把 {@code demo.attachment.storage} 指向该策略名即可，调用方（上传、预览、run 解析）无需改动。
 *
 * <p>实现约定：
 * <ul>
 *   <li>{@link #store} 必须保证 {@code attachmentId} 唯一性，重复写入视为覆盖；</li>
 *   <li>{@link #load} / {@link #delete} 只接受本策略写入的 {@link StoredObject}，
 *       对其他策略或被篡改的 key 必须拒绝（抛 {@link IllegalArgumentException}）；</li>
 *   <li>实现需线程安全，且不得在方法内长期持有阻塞式网络连接（当前均为本地 IO）。</li>
 * </ul>
 */
public interface AttachmentStorage {

    /** 策略名，与 {@code demo.attachment.storage} 配置值匹配。 */
    String strategy();

    /**
     * 保存附件字节。
     *
     * @param attachmentId 附件标识（服务端生成的 UUID），用作存储文件名
     * @param originalName 原始文件名，仅用于推断扩展名与展示
     * @param mediaType    MIME 类型
     * @param data         附件字节
     * @return 存储定位信息
     */
    StoredObject store(String attachmentId, String originalName, String mediaType, byte[] data);

    /**
     * 读取附件字节。
     *
     * @param object 存储定位信息
     * @return 附件字节
     * @throws IllegalArgumentException key 非法或不属于本策略
     * @throws java.util.NoSuchElementException 对象不存在
     */
    byte[] load(StoredObject object);

    /**
     * 删除附件字节（不存在时静默返回）。
     *
     * @param object 存储定位信息
     */
    void delete(StoredObject object);
}
