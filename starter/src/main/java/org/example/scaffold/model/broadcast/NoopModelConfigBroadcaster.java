package org.example.scaffold.model.broadcast;

import lombok.extern.slf4j.Slf4j;

/**
 * 空实现广播器：单节点或内存队列模式下使用，仅记录 debug 日志。
 */
@Slf4j
public class NoopModelConfigBroadcaster implements ModelConfigBroadcaster {

    @Override
    public void publish(ModelConfigEvent event) {
        log.debug("[model][broadcast] 当前未启用跨节点广播，忽略事件：eventId={}，action={}",
                event.eventId(), event.action());
    }
}
