package org.example.scaffold.chat.event;

/**
 * 事件日志中的一条事件记录（坐标 + 载荷）。
 *
 * @param coordinate 事件坐标
 * @param event      事件载荷
 */
public record RunEventRecord(EventCoordinate coordinate, RunEvent event) {

    /** 规范化构造：校验坐标与事件非空。 */
    public RunEventRecord {
        if (coordinate == null) {
            throw new IllegalArgumentException("事件坐标不能为空");
        }
        if (event == null) {
            throw new IllegalArgumentException("事件载荷不能为空");
        }
    }
}
