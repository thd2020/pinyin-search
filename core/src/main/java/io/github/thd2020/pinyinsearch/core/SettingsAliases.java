package io.github.thd2020.pinyinsearch.core;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Chinese aliases for Pixel Search's 51 hardcoded English Android settings actions
 * (from R.array.settings_actions / R.array.settings_titles).
 * Enables searching Settings in Chinese or Pinyin (e.g. "lanya"/"ly"/"蓝牙" -> Bluetooth).
 */
public final class SettingsAliases {
    private static final Map<String, String[]> ALIASES;

    static {
        HashMap<String, String[]> m = new HashMap<>(64);
        m.put("android.settings.DEVICE_INFO_SETTINGS", new String[]{"关于手机", "本机信息", "设备信息", "系统版本"});
        m.put("android.settings.ACCESSIBILITY_SETTINGS", new String[]{"无障碍", "辅助功能"});
        m.put("android.settings.ADD_ACCOUNT_SETTINGS", new String[]{"添加账号", "添加账户"});
        m.put("android.settings.AIRPLANE_MODE_SETTINGS", new String[]{"飞行模式"});
        m.put("android.settings.APPLICATION_SETTINGS", new String[]{"应用管理", "所有应用", "应用程序"});
        m.put("android.settings.MANAGE_ALL_APPLICATIONS_SETTINGS", new String[]{"所有应用", "应用管理", "全部应用"});
        m.put("android.settings.APN_SETTINGS", new String[]{"接入点名称", "移动网络接入点"});
        m.put("android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS", new String[]{"电池优化", "省电优化", "后台耗电"});
        m.put("android.settings.BATTERY_SAVER_SETTINGS", new String[]{"省电模式", "低电量模式"});
        m.put("android.intent.action.POWER_USAGE_SUMMARY", new String[]{"电池", "电量", "耗电"});
        m.put("android.settings.BLUETOOTH_SETTINGS", new String[]{"蓝牙"});
        m.put("android.settings.CAPTIONING_SETTINGS", new String[]{"字幕", "字幕偏好设置"});
        m.put("android.settings.CAST_SETTINGS", new String[]{"投屏", "无线投屏", "屏幕投射"});
        m.put("android.telephony.action.CONFIGURE_VOICEMAIL", new String[]{"语音信箱"});
        m.put("android.settings.NFC_SETTINGS", new String[]{"连接偏好设置", "近场通信"});
        m.put("android.settings.DATA_USAGE_SETTINGS", new String[]{"流量使用", "数据流量", "流量统计"});
        m.put("android.settings.DATE_SETTINGS", new String[]{"日期和时间", "时间设置"});
        m.put("android.settings.MANAGE_DEFAULT_APPS_SETTINGS", new String[]{"默认应用"});
        m.put("android.settings.HOME_SETTINGS", new String[]{"默认主屏幕", "默认桌面", "启动器"});
        m.put("android.settings.APPLICATION_DEVELOPMENT_SETTINGS", new String[]{"开发者选项", "调试"});
        m.put("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS", new String[]{"通知使用权", "设备和应用通知", "通知监听"});
        m.put("android.settings.DISPLAY_SETTINGS", new String[]{"显示", "屏幕", "亮度"});
        m.put("android.settings.NOTIFICATION_POLICY_ACCESS_SETTINGS", new String[]{"勿扰模式", "免打扰", "勿扰权限"});
        m.put("android.settings.ZEN_MODE_PRIORITY_SETTINGS", new String[]{"勿扰模式", "免打扰"});
        m.put("android.settings.FINGERPRINT_ENROLL", new String[]{"指纹", "录入指纹", "生物识别"});
        m.put("android.settings.LOCALE_SETTINGS", new String[]{"语言", "系统语言", "地区"});
        m.put("android.settings.LOCATION_SOURCE_SETTINGS", new String[]{"位置信息", "定位", "位置服务"});
        m.put("android.settings.action.MANAGE_WRITE_SETTINGS", new String[]{"修改系统设置"});
        m.put("android.settings.WIRELESS_SETTINGS", new String[]{"网络和互联网", "无线和网络", "网络设置"});
        m.put("android.settings.NETWORK_OPERATOR_SETTINGS", new String[]{"网络运营商", "移动运营商"});
        m.put("android.settings.WIFI_IP_SETTINGS", new String[]{"网络偏好设置", "高级无线网络"});
        m.put("android.settings.NFC_PAYMENT_SETTINGS", new String[]{"触碰付款", "门禁卡", "钱包支付"});
        m.put("android.settings.NIGHT_DISPLAY_SETTINGS", new String[]{"护眼模式", "夜间模式", "夜览"});
        m.put("android.settings.INPUT_METHOD_SETTINGS", new String[]{"屏幕键盘", "输入法", "虚拟键盘"});
        m.put("android.settings.action.MANAGE_OVERLAY_PERMISSION", new String[]{"悬浮窗权限", "显示在其他应用上层"});
        m.put("android.settings.SYNC_SETTINGS", new String[]{"密码和账号", "账号同步", "账户"});
        m.put("android.settings.HARD_KEYBOARD_SETTINGS", new String[]{"实体键盘", "外接键盘"});
        m.put("android.settings.ACTION_PRINT_SETTINGS", new String[]{"打印", "打印服务"});
        m.put("android.settings.PRIVACY_SETTINGS", new String[]{"隐私", "隐私保护"});
        m.put("android.settings.DREAM_SETTINGS", new String[]{"屏保", "屏幕保护程序"});
        m.put("android.settings.DATA_ROAMING_SETTINGS", new String[]{"手机卡", "数据漫游", "移动网络"});
        m.put("android.settings.SOUND_SETTINGS", new String[]{"声音", "音量", "震动", "铃声"});
        m.put("android.settings.INTERNAL_STORAGE_SETTINGS", new String[]{"存储", "存储空间", "内存"});
        m.put("android.settings.MANAGE_UNKNOWN_APP_SOURCES", new String[]{"安装未知应用", "未知来源"});
        m.put("android.settings.USAGE_ACCESS_SETTINGS", new String[]{"使用情况访问权限", "应用使用情况"});
        m.put("android.settings.USER_DICTIONARY_SETTINGS", new String[]{"个人词典", "用户词典"});
        m.put("android.settings.VOICE_INPUT_SETTINGS", new String[]{"语音输入", "语音助手"});
        m.put("android.settings.VPN_SETTINGS", new String[]{"虚拟专用网", "代理"});
        m.put("android.settings.VR_LISTENER_SETTINGS", new String[]{"虚拟现实服务"});
        m.put("android.settings.WEBVIEW_SETTINGS", new String[]{"网页视图", "内核"});
        m.put("android.settings.WIFI_SETTINGS", new String[]{"无线局域网", "无线网络", "网络"});
        ALIASES = Collections.unmodifiableMap(m);
    }

    private SettingsAliases() {}

    public static String[] getAliases(String action) {
        if (action == null) return null;
        return ALIASES.get(action);
    }

    public static int size() {
        return ALIASES.size();
    }
}
