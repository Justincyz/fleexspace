package com.fleexspace.common.security;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * 出站 URL SSRF 守卫（深挖四十三轮，§149 登记 callbackUrl/webhook SSRF）：
 * 服务端主动 POST 的目标地址（ERP callbackUrl、企业微信 webhook）由运营/
 * 客户配置，此前保存面只查 https 前缀或不查，可指向回环/内网/云元数据
 * 地址借服务器探内网。口径：
 * <ul>
 *   <li>保存期 {@link #assertConfigurable}：仅 http/https、禁 userinfo、
 *       主机名非空；字面 IP 与 localhost 类主机名按私网口径直接拒绝，
 *       不做 DNS 解析（保存期解析会被 rebinding 绕过且拖慢保存）；</li>
 *   <li>发送期 {@link #assertResolvablePublic}：解析全部 A/AAAA，任一落
 *       回环/私网/链路本地（含 169.254.169.254 元数据）/组播/未指定即
 *       拒绝（防 DNS rebinding 把公网名解析到内网）。残余 TOCTOU（解析与
 *       连接间二次解析）登记不半修，需连接层钉 IP 整包。</li>
 * </ul>
 * 拒绝文案不回显完整 URL（webhook 地址含 key，凭证规格）。
 */
public final class OutboundUrlGuard {

    private OutboundUrlGuard() {
    }

    /**
     * 运营者显式白名单（深挖四十四轮采纳 QA133 D-133-01 设计、后端独立
     * 实现）：系统属性 {@code fleex.outbound.allowed-hosts} 逗号分隔精确
     * 主机名（大小写不敏感、无通配/子域沾光），默认空=全拒私网，生产
     * 口径不变。仅部署者 JVM 启动参数可设，租户配置数据无法影响，配置面
     * 用户不能自助放行；用途限测试假端点/受控内网 ERP，设了即自担该
     * 主机的 SSRF 面，须在部署清单登记。结构校验（scheme/userinfo/主机
     * 名）先行，白名单只豁免私网判定；保存期与发送期复检同受约束，
     * 否则保存放行、发送必拒的配置是死配置。
     */
    private static boolean isAllowlisted(String host) {
        String raw = System.getProperty("fleex.outbound.allowed-hosts", "");
        if (raw.isBlank() || host == null) {
            return false;
        }
        for (String allowed : raw.split(",")) {
            if (allowed.trim().equalsIgnoreCase(host)) {
                return true;
            }
        }
        return false;
    }

    /** 保存期校验：结构合法 + 字面私网目标拒绝。url 为 null/空白视为未配置，放行。 */
    public static void assertConfigurable(String url, String label) {
        if (url == null || url.isBlank()) {
            return;
        }
        URI uri = parse(url, label);
        String host = uri.getHost();
        if (isAllowlisted(host)) {
            return;
        }
        if (isLocalHostname(host) || isLiteralPrivateIp(host)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    label + "不得指向回环/内网/链路本地地址");
        }
    }

    /** 发送期校验：DNS 解析后逐地址复检，任一私网即拒绝（fail-closed）。 */
    public static void assertResolvablePublic(String url, String label) {
        URI uri = parse(url, label);
        String host = uri.getHost();
        if (isAllowlisted(host)) {
            return;
        }
        if (isLocalHostname(host)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    label + "不得指向回环/内网/链路本地地址");
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    label + "主机名无法解析，已拒绝发送");
        }
        for (InetAddress address : addresses) {
            if (isPrivate(address)) {
                throw new BizException(ErrorCode.VALIDATION_FAILED,
                        label + "解析到回环/内网/链路本地地址，已拒绝发送");
            }
        }
    }

    private static URI parse(String url, String label) {
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, label + "格式不合法");
        }
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    label + "须为 http/https 地址");
        }
        if (uri.getUserInfo() != null) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    label + "不得携带 userinfo");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, label + "缺少主机名");
        }
        return uri;
    }

    private static boolean isLocalHostname(String host) {
        String h = host.toLowerCase();
        return h.equals("localhost") || h.endsWith(".localhost")
                || h.endsWith(".local") || h.endsWith(".internal");
    }

    private static boolean isLiteralPrivateIp(String host) {
        String h = host.startsWith("[") && host.endsWith("]")
                ? host.substring(1, host.length() - 1) : host;
        boolean literal = h.matches("[0-9.]+") || h.contains(":");
        if (!literal) {
            return false;
        }
        try {
            return isPrivate(InetAddress.getByName(h));
        } catch (UnknownHostException e) {
            // 字面形态却解析不了（如 999.1.1.1）：按不合法拒绝，不放行探活
            throw new BizException(ErrorCode.VALIDATION_FAILED, "出站地址主机名不合法");
        }
    }

    private static boolean isPrivate(InetAddress address) {
        if (address.isLoopbackAddress() || address.isSiteLocalAddress()
                || address.isLinkLocalAddress() || address.isMulticastAddress()
                || address.isAnyLocalAddress()) {
            return true;
        }
        byte[] b = address.getAddress();
        if (b.length == 4) {
            int first = b[0] & 0xff;
            int second = b[1] & 0xff;
            // Java isSiteLocal 不含的保留段：CGNAT 100.64/10、基准测试 198.18/15、文档段不拦
            return (first == 100 && second >= 64 && second <= 127)
                    || (first == 198 && (second == 18 || second == 19))
                    || first == 0;
        }
        // IPv6 ULA fc00::/7（isSiteLocal 已含 fec0::/10 旧口径，ULA 补齐）
        return (b[0] & 0xfe) == 0xfc;
    }
}
