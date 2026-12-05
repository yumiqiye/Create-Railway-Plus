package qingjiang.railway.dispatch;

/**
 * 调度事件：供服务端调度日志与管理员聊天推送共用。
 * manual=true 表示人工操作（调度台改派/交还），alert=true 表示失败/异常告警。
 */
public record DispatchEvent(String text, boolean manual, boolean alert) {

    public static DispatchEvent auto(String text) {
        return new DispatchEvent(text, false, false);
    }

    public static DispatchEvent manual(String text) {
        return new DispatchEvent(text, true, false);
    }

    public static DispatchEvent alert(String text) {
        return new DispatchEvent(text, false, true);
    }
}
