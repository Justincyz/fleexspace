// 文件说明：领星 OMS 官方 API 客户端——签名拉单/拉费用、订单映射、
// 文本字段统一归一（Unicode 空白、零宽/Cf/Mn/Cc 不可见字符与
// 空白冒充字符族，按 code point 判定，两侧同口径；身份字段另做
// NFKC+同形字/连字符族映射，自由文本保留原样）。
// 来源：开发文档/领星数据获取与同步研究-20261229.md；深挖五十九至八十六轮。
package com.fleexspace.integration.adapters.lingxing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.integration.service.OrderPoolService.PushLine;
import com.fleexspace.integration.service.OrderPoolService.PushOrderCommand;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * 领星 OMS API v1 客户端骨架（研究文档 2026-12-29）：只读拉取，
 * 出库详情/分页映射到订单池 PushOrderCommand，identity key =
 * LINGXING:&lt;出库单号&gt;（缺失回落参考单号）幂等去重。
 * 写接口不对生产租户调用；列表接口路径待实操账号 apidoc 核实，
 * 暂按 outboundOrder/page 占位并登记。响应宽容解析，未知字段忽略。
 */
public class LingxingOmsClient {

    static final String DETAIL_PATH = "/openapi/v1/outboundOrder/detail";
    static final String PAGE_PATH = "/openapi/v1/outboundOrder/page";
    /** 费用分页路径占位（深挖六十五轮同单对照骨架），待实操账号 apidoc 核实登记。 */
    static final String FEE_PAGE_PATH = "/openapi/v1/fee/page";

    /** 领星费用行（深挖六十五轮）：同单多行，聚合对照见 LingxingFeeReconciliationService。 */
    public record LingxingFee(String outboundOrderNo, String referenceNo,
                              String feeType, BigDecimal amount, String currency) {}

    /** 费用分页结果：可对照费用行与被拒清单分开，拒绝不静默。 */
    public record FeePageResult(List<LingxingFee> fees, List<RejectedOrder> rejections) {}

    /** 页内被拒单据（深挖六十轮 D-149-01）：index 为页内序号，reason 明示拒绝因；
     *  同步调用方经 exceptionSink 逐条落 int_exception 异常队列
     *  （VALIDATION_FAILED，绑连接/责任人），守「异常必有落点」。 */
    public record RejectedOrder(int index, String reason) {}

    /** 分页拉取结果：可入池命令与被拒清单分开，拒绝不静默。 */
    public record PageResult(List<PushOrderCommand> commands, List<RejectedOrder> rejections) {}

    private final LingxingTransport transport;
    private final String baseUrl;
    private final LingxingCredentials credentials;
    private final LongSupplier epochSeconds;
    private final Consumer<RejectedOrder> exceptionSink;
    private final ObjectMapper mapper = new ObjectMapper();

    public LingxingOmsClient(LingxingTransport transport, String baseUrl,
                             LingxingCredentials credentials, LongSupplier epochSeconds) {
        this(transport, baseUrl, credentials, epochSeconds, null);
    }

    public LingxingOmsClient(LingxingTransport transport, String baseUrl,
                             LingxingCredentials credentials, LongSupplier epochSeconds,
                             Consumer<RejectedOrder> exceptionSink) {
        this.transport = transport;
        this.baseUrl = baseUrl;
        this.credentials = credentials;
        this.epochSeconds = epochSeconds;
        this.exceptionSink = exceptionSink;
    }

    public PushOrderCommand fetchOrderDetail(String outboundOrderNo) {
        JsonNode data = call(DETAIL_PATH, Map.of("outboundOrderNo", outboundOrderNo));
        return mapOrder(data);
    }

    public PageResult fetchOrderPageResult(int current, int size) {
        return fetchOrderPageResult(current, size, null, null);
    }

    /** 时间窗分页（深挖六十四轮增量同步）：startTime/endTime 秒级 epoch，
     *  字段名待实操账号 apidoc 核实（登记），null 时不下发。 */
    public PageResult fetchOrderPageResult(int current, int size,
                                           Long startTimeEpochSec, Long endTimeEpochSec) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("current", current);
        params.put("size", size);
        if (startTimeEpochSec != null) {
            params.put("startTime", startTimeEpochSec);
        }
        if (endTimeEpochSec != null) {
            params.put("endTime", endTimeEpochSec);
        }
        JsonNode data = call(PAGE_PATH, params);
        JsonNode records = data.has("records") ? data.get("records") : data;
        List<PushOrderCommand> out = new ArrayList<>();
        List<RejectedOrder> rejections = new ArrayList<>();
        if (records != null && records.isArray()) {
            int index = 0;
            for (JsonNode r : records) {
                try {
                    out.add(mapOrder(r));
                } catch (LingxingTransport.LingxingMappingException e) {
                    RejectedOrder rejected = new RejectedOrder(index, e.getMessage());
                    rejections.add(rejected);
                    if (exceptionSink != null) {
                        exceptionSink.accept(rejected);
                    }
                }
                index++;
            }
        }
        return new PageResult(out, rejections);
    }

    /** 无拒绝落点时整页明示拒绝，绝不静默吞掉无号单（D-149-01）。 */
    public List<PushOrderCommand> fetchOrderPage(int current, int size) {
        PageResult result = fetchOrderPageResult(current, size);
        if (!result.rejections().isEmpty() && exceptionSink == null) {
            throw new LingxingTransport.LingxingMappingException(
                    "领星分页含 " + result.rejections().size()
                            + " 张不可入池单据且未配置异常队列落点: "
                            + result.rejections().get(0).reason());
        }
        return result.commands();
    }

    /** 费用分页拉取（深挖六十五轮）：无单号或无金额行明示拒绝并经 sink 落点。
     *  深挖六十七轮（D-156-01）：币种缺失/空白行同样明示拒绝落异常，
     *  不入对照静默求和。 */
    public FeePageResult fetchFeePageResult(int current, int size,
                                            Long startTimeEpochSec, Long endTimeEpochSec) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("current", current);
        params.put("size", size);
        if (startTimeEpochSec != null) {
            params.put("startTime", startTimeEpochSec);
        }
        if (endTimeEpochSec != null) {
            params.put("endTime", endTimeEpochSec);
        }
        JsonNode data = call(FEE_PAGE_PATH, params);
        JsonNode records = data.has("records") ? data.get("records") : data;
        List<LingxingFee> fees = new ArrayList<>();
        List<RejectedOrder> rejections = new ArrayList<>();
        if (records != null && records.isArray()) {
            int index = 0;
            for (JsonNode r : records) {
                String outboundNo = textIdentity(r, "outboundOrderNo");
                BigDecimal amount = decimal(r, "amount");
                String currency = textIdentity(r, "currency");
                if (currency != null) {
                    // 深挖六十八/七十一轮：币种 Unicode 空白归一+大写，
                    // 与对照层本地侧统一口径。
                    currency = stripUnicodeWhitespace(currency)
                            .toUpperCase(java.util.Locale.ROOT);
                }
                if (outboundNo == null || amount == null
                        || currency == null || currency.isEmpty()) {
                    RejectedOrder rejected = new RejectedOrder(index,
                            outboundNo == null || amount == null
                                    ? "领星费用行出库单号或金额缺失，无法同单对照，拒绝"
                                    : "领星费用行币种缺失，无法同单对照，拒绝");
                    rejections.add(rejected);
                    if (exceptionSink != null) {
                        exceptionSink.accept(rejected);
                    }
                } else {
                    fees.add(new LingxingFee(outboundNo, textIdentity(r, "referenceNo"),
                            textIdentity(r, "feeType"), amount, currency));
                }
                index++;
            }
        }
        return new FeePageResult(fees, rejections);
    }

    private JsonNode call(String path, Map<String, Object> dataMap) {
        try {
            String data = mapper.writeValueAsString(dataMap);
            String reqTime = String.valueOf(epochSeconds.getAsLong());
            Map<String, String> signParams = new LinkedHashMap<>();
            signParams.put("appKey", credentials.appKey());
            signParams.put("reqTime", reqTime);
            signParams.put("data", data);
            String sign = LingxingSigner.sign(credentials.appSecret(), path, signParams);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("appKey", credentials.appKey());
            body.put("reqTime", reqTime);
            body.put("data", dataMap);
            body.put("sign", sign);
            String resp = transport.postJson(baseUrl + path,
                    Map.of("Content-Type", "application/json"), mapper.writeValueAsString(body));
            JsonNode root = mapper.readTree(resp);
            int code = root.path("code").asInt(-1);
            if (code != 0 && code != 200) {
                throw new LingxingTransport.LingxingApiException(
                        "领星 API 错误 code=" + code + " message="
                                + redact(root.path("message").asText("")));
            }
            return root.path("data");
        } catch (LingxingTransport.LingxingApiException e) {
            throw e;
        } catch (Exception e) {
            // 不挂 cause：cause message 可能回显 secret 入日志（D-149-02 纵深防御）。
            throw new LingxingTransport.LingxingApiException(
                    "领星 API 调用失败: " + redact(e.getMessage()));
        }
    }

    /** 服务端/中间层回显 secret 时脱敏后再抛（深挖六十轮 D-149-02）。 */
    private String redact(String message) {
        if (message == null) {
            return "";
        }
        String secret = credentials.appSecret();
        return secret == null || secret.isEmpty() ? message : message.replace(secret, "***");
    }

    /** 领星出库单 → 订单池命令。字段名按公开文档/批次实测口径，待实操账号核字段全集。 */
    static PushOrderCommand mapOrder(JsonNode n) {
        String outboundNo = textIdentity(n, "outboundOrderNo");
        String referenceNo = textIdentity(n, "referenceNo");
        if (outboundNo == null && referenceNo == null) {
            // D-149-01：皆缺时明示拒绝，禁止 LINGXING:null 同键互撞被幂等误去重。
            throw new LingxingTransport.LingxingMappingException(
                    "领星出库单出库单号与参考单号皆缺失，无业务身份键，拒绝入池");
        }
        String identity = "LINGXING:" + (outboundNo != null ? outboundNo : referenceNo);
        List<PushLine> lines = new ArrayList<>();
        JsonNode items = n.has("items") ? n.get("items") : n.path("productList");
        if (items.isArray()) {
            for (JsonNode it : items) {
                lines.add(new PushLine(textIdentity(it, "sku"), it.path("qty").asInt(
                        it.path("quantity").asInt(0)), text(it, "productName"),
                        null, null, null, null,
                        decimal(it, "declaredPrice")));
            }
        }
        JsonNode addr = n.path("receiver");
        return new PushOrderCommand(
                outboundNo != null ? outboundNo : referenceNo, identity,
                referenceNo, textIdentity(n, "customerCode"),
                textIdentity(n, "warehouseCode"), textIdentity(n, "channelCode"),
                text(addr, "name"), text(addr, "country"), text(addr, "state"),
                text(addr, "city"), text(addr, "address"), text(addr, "zipCode"),
                decimal(n, "declaredAmount"), textIdentity(n, "currency"), lines);
    }

    /** 文本字段统一 Unicode 空白归一（深挖七十轮 D-159-01 trim、
     *  七十一轮 D-160-01 扩全角/不换行空格，与对照层单号/币种同口径）；
     *  缺失/null/纯空白归一为 null。 */
    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        String stripped = stripUnicodeWhitespace(v.asText());
        return stripped.isEmpty() ? null : stripped;
    }

    /** Unicode 空白归一（深挖七十一轮 D-160-01）：strip() 去普通空白与
     *  全角空格 U+3000 等，但不去不换行空格族（U+00A0/U+2007/U+202F，
     *  Character.isWhitespace 为 false）与 BOM U+FEFF，须显式补去；
     *  中文 Excel/输入法复制填充常见。对照层单号/币种两侧同用此口径。
     *  深挖七十二轮 D-161-01 扩零宽字符族、七十三轮 D-162-01 扩
     *  Unicode Cf 格式字符族、七十四轮 D-163-01 改按 code point 判定
     *  （增补平面 Cf/Mn 不漏检）并扩 Cc 控制字符与空白冒充字符族、
     *  七十五轮 D-164-01 扩 Cn/Co/U+FFFD 与 Me/Mc 组合记号族
     *  （isInvisibleFormat），两侧同口径。 */
    static String stripUnicodeWhitespace(String s) {
        if (s == null) {
            return null;
        }
        int start = 0, end = s.length();
        while (start < end) {
            int cp = s.codePointAt(start);
            if (!isUnicodeWhitespace(cp)) {
                break;
            }
            start += Character.charCount(cp);
        }
        while (end > start) {
            int cp = s.codePointBefore(end);
            if (!isUnicodeWhitespace(cp)) {
                break;
            }
            end -= Character.charCount(cp);
        }
        return s.substring(start, end);
    }

    private static boolean isUnicodeWhitespace(int cp) {
        return Character.isWhitespace(cp)
                || cp == 0x00A0 || cp == 0x2007 || cp == 0x202F
                || isInvisibleFormat(cp);
    }

    /** 不可见填充字符（深挖七十三轮 D-162-01、七十四轮 D-163-01）：
     *  按 code point 判定（增补平面字符 char 逐字判定 type=SURROGATE
     *  会漏检，QA163 探针实证）。含 Unicode Cf 类（Character.FORMAT，
     *  含零宽族 U+200B–U+200D/U+2060、BOM U+FEFF、软连字符 U+00AD、
     *  方向标记/嵌入/隔离、阿拉伯字母标记 U+061C、蒙古元音分隔符
     *  U+180E、增补平面语言标签 U+E0001/标签空格 U+E0020 等）、
     *  Mn 类（Character.NON_SPACING_MARK，含组合连接符 U+034F、
     *  变体选择符 U+FE00–U+FE0F 与增补变体选择符 U+E0100–U+E01EF）、
     *  Cc 类控制字符（Character.CONTROL，U+0000–U+001F/U+007F–U+009F，
     *  含 U+0085 次行符）、孤立代理（Character.SURROGATE，非法编码
     *  残留）；另补空白冒充字符族（Hangul 填充 U+115F/U+1160/U+3164、
     *  半角 Hangul 填充 U+FFA0、盲文空白 U+2800、对象替换符 U+FFFC，
     *  渲染为空白但类别为 Lo/So，复制粘贴填充常见）。
     *  深挖七十五轮 D-164-01 扩：Cn 未分配（Character.UNASSIGNED，
     *  U+0378/U+2065 等无合法语义）、Co 私用（Character.PRIVATE_USE，
     *  U+E000/U+F8FF 图标字体复制常见、含增补私用 U+F0000 起）、
     *  替换符 U+FFFD（编码损坏残留，类别 So 须显式补）、组合记号
     *  Me 围合（Character.ENCLOSING_MARK，U+20DD）与 Mc 间距
     *  （Character.COMBINING_SPACING_MARK，U+093E）——Me/Mc 与 Mn
     *  同口径：身份字段内部去除，自由文本内部保留合法组合语义、
     *  仅去边缘填充。 */
    private static boolean isInvisibleFormat(int cp) {
        int type = Character.getType(cp);
        return type == Character.FORMAT
                || type == Character.NON_SPACING_MARK
                || type == Character.ENCLOSING_MARK
                || type == Character.COMBINING_SPACING_MARK
                || type == Character.CONTROL
                || type == Character.SURROGATE
                || type == Character.UNASSIGNED
                || type == Character.PRIVATE_USE
                || cp == 0x115F || cp == 0x1160 || cp == 0x3164
                || cp == 0xFFA0 || cp == 0x2800 || cp == 0xFFFC
                || cp == 0xFFFD;
    }

    /** 枚举段组合记号（深挖八十八至九十轮 D-177-01/D-178-01/
     *  D-179-01 逐段枚举、九十一轮 D-180-01 边缘口径统一）：
     *  组合附加符号及扩展块、各文字系统组合记号全段（含段内
     *  未分配保留码点与 Lo/So 类泰文/乐谱记号）。内部归一
     *  '-'、边缘按填充去除，见 normalizeIdentity。 */
    private static boolean isEnumeratedCombiningMark(int cp) {
        return (cp >= 0x0300 && cp <= 0x036F)
                || (cp >= 0x1AB0 && cp <= 0x1AFF)
                || (cp >= 0x1DC0 && cp <= 0x1DFF)
                || (cp >= 0xFE20 && cp <= 0xFE2F)
                || (cp >= 0x20D0 && cp <= 0x20FF)
                || (cp >= 0x0483 && cp <= 0x0489)
                || (cp >= 0x0591 && cp <= 0x05BD)
                || (cp >= 0x064B && cp <= 0x065F)
                || cp == 0x0670
                || (cp >= 0x0E31 && cp <= 0x0E3A)
                || (cp >= 0x1D165 && cp <= 0x1D172)
                || (cp >= 0x17B4 && cp <= 0x17B5)
                || (cp >= 0x2CEF && cp <= 0x2CF1)
                || (cp >= 0xA8E0 && cp <= 0xA8F1)
                || (cp >= 0x10376 && cp <= 0x1037A)
                || cp == 0xFB1E;
    }

    /** 可见分隔符（深挖八十九/九十一轮）：卢恩标点、修饰声调
     *  字母、双低线，非组合记号，边缘亦归一 '-'。 */
    private static boolean isVisibleSeparator(int cp) {
        return cp == 0x16EC || cp == 0x16ED
                || (cp >= 0xA700 && cp <= 0xA71F)
                || cp == 0x2017;
    }

    /** 不可见记号（深挖九十轮裁定维持移除）：组合连接符、变体
     *  选择符、蒙古自由变体选择符，非可见分隔符。 */
    private static boolean isInvisibleMark(int cp) {
        return cp == 0x034F
                || (cp >= 0xFE00 && cp <= 0xFE0F)
                || (cp >= 0xE0100 && cp <= 0xE01EF)
                || (cp >= 0x180B && cp <= 0x180D);
    }

    /** 相邻判定透明不可见符（深挖九十九轮 D-188-01）：全部
     *  isInvisibleFormat 不可见符（Cf/Cc/Co/Cn/U+FFFD/U+115F/
     *  U+2800 等，含不可见记号）夹在组合记号串与分隔符之间时
     *  不打断吸收相邻性，其本身维持移除口径；身份组合记号
     *  本身（Mn/Me/Mc 与枚举段，含段内 Cn）是记号串成员、
     *  非透明填充，不在此列。 */
    private static boolean isTransparentInvisible(int cp) {
        return isInvisibleFormat(cp) && !isIdentityCombiningMark(cp);
    }

    /** 身份字段组合记号：枚举段（深挖八十八至九十一轮）或
     *  Mn/Me/Mc 通则（深挖九十轮），不可见记号除外。 */
    private static boolean isIdentityCombiningMark(int cp) {
        if (isInvisibleMark(cp)) {
            return false;
        }
        int type = Character.getType(cp);
        return isEnumeratedCombiningMark(cp)
                || type == Character.NON_SPACING_MARK
                || type == Character.ENCLOSING_MARK
                || type == Character.COMBINING_SPACING_MARK;
    }

    /** 分隔符形（深挖九十二轮 D-181-01、九十三轮 D-182-01、
     *  九十四轮 D-183-01、九十五轮 D-184-01、九十六轮
     *  D-185-01）：组合记号串贴
     *  此类字符时整串吸收。
     *  含真分隔符（- _ / \ : ; | ~ ' " ` . ,）、可见分隔符、
     *  空白族、同形字表归一 '-'/撇号的变体形、NFKC 前预映射
     *  变体形（含全角 －＇＂｀．｢｣），及 NFKC 分解后才命中
     *  分隔符口径者（半角中点 U+FF65→U+30FB、希腊 ano
     *  teleia U+0387→U+00B7、小连字符 U+FE63→'-'）、逗号族
     *  与标点族（! # $ % & ( ) * + < = > ? @ [ ] ^ { } 真形
     *  及全角/小形，本身保留、仅吸收记号；小分号 U+FE54→;、
     *  全角引号 U+FF02→"、小反斜线 U+FE68→\ 同此口径）、
     *  符号族（©®°±×÷§¶†‡‰€£¥¢、全角货币符、★✓→、
     *  倒问号/倒叹号，本身保留真形、仅吸收记号）、其余
     *  符号族（¤¬、货币符 ₹₽₩₿₺、数学符 ∑√∞≈≠≤≥、装饰符
     *  ☆✔✗♥♠♣♦♪、箭头 ←↑↓↔⇒、‱‸※℮ 与全角 ￢￦，本身
     *  保留真形、仅吸收记号）、全角断线 ￤ 与间距克隆符
     *  ¨¯´¸￣（归一单个 '-'、记号吸收不生成双连字符/
     *  空格形）。ªºµ²³¹ 与 ™№ 等 NFKC 分解为字母数字者
     *  为内容字符，不在此列。
     *  深挖九十七轮 D-186-01：符号族改按 Unicode 通用类别
     *  S 类通则（Sm 数学/Sc 货币/Sk 修饰/So 其余符号）纳入
     *  吸收口径、本身保留真形，免逐族枚举；〰 U+3030（Pd）/
     *  〽 U+303D（Po）非 S 类显式补入。NFKC 分解含 ASCII
     *  字母数字者（™№Ⓐⓐ℃㎡ 等）为内容字符不纳入（℮ 等
     *  已显式列入者优先）；不可见符号（U+FFFD/U+FFFC/
     *  U+2800）维持移除口径不吸收，免与真单互撞。
     *  深挖九十八轮 D-187-01：标点族同理改按 Unicode 通用
     *  类别 P 类通则（Pc 连接/Pd 破折/Ps 开括号/Pe 闭括号/
     *  Pi 始引号/Pf 终引号/Po 其余标点）纳入吸收口径、本身
     *  保留真形（CJK 括号 〈〉《》【】〔〕〖〗〘〙〚〛、
     *  ⁎⁑⁂⁓、⁀⁔‿ 等），免逐族枚举；NFKC 分解含 ASCII
     *  字母数字者为内容字符不纳入、不可见符维持移除口径
     *  不吸收，同 S 类通则例外。 */
    private static boolean isSeparatorLike(int cp) {
        if (isVisibleSeparator(cp)
                || Character.isWhitespace(cp)
                || cp == 0x00A0 || cp == 0x2007 || cp == 0x202F
                || cp == 0x2028 || cp == 0x2029 || cp == 0x1680
                || (cp >= 0x2000 && cp <= 0x200A)
                || cp == 0x205F || cp == 0x3000) {
            return true;
        }
        // 真分隔符与标点族真形（D-183-01 裁定：标点本身保留、
        // 仅纳入吸收口径，同逗号族）
        if ("-_/\\:;|~'\"`.,!#$%&()*+<=>?@[]^{}".indexOf(cp) >= 0) {
            return true;
        }
        int mapped = homoglyphToLatin(cp);
        if (mapped == '-' || mapped == '\'') {
            return true;
        }
        if ("ʰʱʲʳʴʵʶʷʸˠˡˢˣˤ″‶‴⁗˝˘˙˚˛˜․‥…﹒﹍﹏＿；｜～／＼：﹕"
                .indexOf(cp) >= 0
                || cp == 0xFF0D || cp == 0xFF07 || cp == 0xFF02
                || cp == 0xFF40 || cp == 0xFF0E
                || cp == 0xFF62 || cp == 0xFF63
                || cp == 0x2011 || cp == 0xFE58
                // NFKC 分解后才命中分隔符口径者（D-182-01）：
                // 半角中点/希腊 ano teleia 分解为中点归一 '-'，
                // 小连字符分解为真连字符；逗号族本身保留、
                // 仅纳入吸收口径（裁定见 normalizeIdentity）。
                || cp == 0xFF65 || cp == 0x0387 || cp == 0xFE63
                || cp == 0xFF0C || cp == 0x3001 || cp == 0xFF64
                || cp == 0xFE50 || cp == 0xFE51
                || cp == 0x3002 || cp == 0xFF61
                // 小形真分隔符与标点族全角/小形（D-183-01）：
                // 小分号/小反斜线分解为真 ; \ 保留，标点族
                // 全角/小形分解为真标点保留，均仅吸收记号。
                // （原表 U+FF22 为全角字母 B 系笔误、应为全角
                // 引号 U+FF02，本轮更正，免记号贴全角 B 被
                // 吸收误撞。）
                || cp == 0xFE54 || cp == 0xFE68
                || cp == 0xFF01 || (cp >= 0xFF03 && cp <= 0xFF06)
                || (cp >= 0xFF08 && cp <= 0xFF0B)
                || cp == 0xFF1C || cp == 0xFF1D || cp == 0xFF1E
                || cp == 0xFF1F || cp == 0xFF20
                || cp == 0xFF3B || cp == 0xFF3D || cp == 0xFF3E
                || cp == 0xFF5B || cp == 0xFF5D
                || cp == 0xFF5F || cp == 0xFF60
                || cp == 0xFE56 || cp == 0xFE57
                || (cp >= 0xFE59 && cp <= 0xFE5E)
                || (cp >= 0xFE5F && cp <= 0xFE62)
                || (cp >= 0xFE64 && cp <= 0xFE66)
                || (cp >= 0xFE69 && cp <= 0xFE6B)
                // 符号族（D-184-01）：©®°±×÷§¶†‡‰€£¥¢、
                // ★✓→、倒问号/倒叹号本身保留真形（全角货币
                // 符 U+FFE0/FFE1/FFE5 经 NFKC 归一 ¢£¥），
                // 均仅吸收记号，同标点族裁定。
                || cp == 0x00A9 || cp == 0x00AE || cp == 0x00B0
                || cp == 0x00B1 || cp == 0x00D7 || cp == 0x00F7
                || cp == 0x00A7 || cp == 0x00B6 || cp == 0x2020
                || cp == 0x2021 || cp == 0x2030 || cp == 0x20AC
                || cp == 0x00A3 || cp == 0x00A5 || cp == 0x00A2
                || cp == 0xFFE0 || cp == 0xFFE1 || cp == 0xFFE5
                || cp == 0x2605 || cp == 0x2713 || cp == 0x2192
                || cp == 0x00BF || cp == 0x00A1
                // 其余符号族（D-185-01）：¤¬、货币符 ₹₽₩₿₺、
                // 数学符 ∑√∞≈≠≤≥、装饰符 ☆✔✗♥♠♣♦♪、箭头
                // ←↑↓↔⇒、‱‸※℮ 本身保留真形（全角 ￢￦ 经
                // NFKC 归一 ¬₩），均仅吸收记号，同符号族裁定。
                || cp == 0x00A4 || cp == 0x00AC || cp == 0x20B9
                || cp == 0x20BD || cp == 0x20A9 || cp == 0x20BF
                || cp == 0x20BA || cp == 0x2211 || cp == 0x221A
                || cp == 0x221E || cp == 0x2248 || cp == 0x2260
                || cp == 0x2264 || cp == 0x2265 || cp == 0x2606
                || cp == 0x2714 || cp == 0x2717 || cp == 0x2665
                || cp == 0x2660 || cp == 0x2663 || cp == 0x2666
                || cp == 0x266A || cp == 0x2190 || cp == 0x2191
                || cp == 0x2193 || cp == 0x2194 || cp == 0x21D2
                || cp == 0x2031 || cp == 0x2038 || cp == 0x203B
                || cp == 0x212E || cp == 0xFFE2 || cp == 0xFFE6
                // 全角断线 ￤（NFKC 分解为 ¦ 后归一 '-'）与
                // 间距克隆符 ¨¯´¸￣（NFKC 前归一 '-'，见
                // normalizeIdentity）：记号贴其前后吸收，
                // 不生成双连字符/空格形（D-185-01）。
                || cp == 0xFFE4 || cp == 0x00A8 || cp == 0x00AF
                || cp == 0x00B4 || cp == 0x00B8 || cp == 0xFFE3
                // 〰〽 非 S 类（Pd/Po）显式补入（D-186-01）
                || cp == 0x3030 || cp == 0x303D) {
            return true;
        }
        // 符号族通则（D-186-01）：Unicode 通用类别 S 类
        // （Sm 数学/Sc 货币/Sk 修饰/So 其余符号）一律纳入
        // 吸收口径、本身保留真形，免逐族枚举（货币符
        // ₱₴₸₼₾、数学符 ∀∃∅∈ 等、箭头/装饰/几何/杂项/
        // 技术符、㊗㊙ 经 NFKC 归一祝/秘均同口径）。
        // 例外：NFKC 分解含 ASCII 字母数字者（™→TM、№→No、
        // Ⓐ→A、℃→°C、㎡→m2）为内容字符不纳入，记号贴其
        // 前仍生成单个 '-' 不互撞（℮ 等已显式列入者优先，
        // 见上表）；不可见符号（U+FFFD/U+FFFC/U+2800）维持
        // 移除口径不吸收，免吸收后与真单互撞；组合记号
        // 本身不作分隔符形。
        int type = Character.getType(cp);
        if (type == Character.MATH_SYMBOL
                || type == Character.CURRENCY_SYMBOL
                || type == Character.MODIFIER_SYMBOL
                || type == Character.OTHER_SYMBOL) {
            return !isInvisibleFormat(cp)
                    && !isIdentityCombiningMark(cp)
                    && !nfkcHasAsciiAlphanumeric(cp);
        }
        // 标点族通则（D-187-01）：Unicode 通用类别 P 类
        // （Pc 连接/Pd 破折/Ps 开括号/Pe 闭括号/Pi 始引号/
        // Pf 终引号/Po 其余标点）一律纳入吸收口径、本身
        // 保留真形，免逐族枚举（CJK 括号 〈〉《》【】〔〕
        // 〖〗〘〙〚〛、⁎⁑⁂⁓、⁀⁔‿ 与各文字系统句读均
        // 同口径；〰〽 已显式列入者优先，见上表）。
        // 例外同 S 类通则：NFKC 分解含 ASCII 字母数字者为
        // 内容字符不纳入；不可见符维持移除口径不吸收；
        // 组合记号本身不作分隔符形。
        if (type == Character.CONNECTOR_PUNCTUATION
                || type == Character.DASH_PUNCTUATION
                || type == Character.START_PUNCTUATION
                || type == Character.END_PUNCTUATION
                || type == Character.INITIAL_QUOTE_PUNCTUATION
                || type == Character.FINAL_QUOTE_PUNCTUATION
                || type == Character.OTHER_PUNCTUATION) {
            return !isInvisibleFormat(cp)
                    && !isIdentityCombiningMark(cp)
                    && !nfkcHasAsciiAlphanumeric(cp);
        }
        return false;
    }

    /** NFKC 分解是否含 ASCII 字母数字（D-186-01）：含者为
     *  内容字符（™№Ⓐ℃㎡ 等），不纳入符号族吸收口径。 */
    private static boolean nfkcHasAsciiAlphanumeric(int cp) {
        String decomposed = java.text.Normalizer.normalize(
                new String(Character.toChars(cp)),
                java.text.Normalizer.Form.NFKC);
        for (int i = 0; i < decomposed.length(); i++) {
            char c = decomposed.charAt(i);
            if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z')) {
                return true;
            }
        }
        return false;
    }

    /** 身份字段归一（深挖七十三轮 D-162-01）：单号/币种/SKU/客户码等
     *  身份字段中不可见填充字符无合法语义，内部亦去除（与边缘填充
     *  同口径）；自由文本（品名/姓名/地址）不走此口径，内部零宽
     *  连接符/非连接符、组合记号与合法增补平面字符保留语义，
     *  仅去边缘填充。
     *  深挖七十六轮 D-165-01：先 NFKC 兼容归一（全角字母/数字/连字符、
     *  带圈/上标、半角片假名、罗马数字、连字等归一为标准写法，
     *  中文输入法全角误输为真实场景），再去边缘与内部不可见填充；
     *  NFKC 分解可能产生边缘空格/组合记号（如分音符 U+00A8），
     *  故归一后仍走同一套填充去除。自由文本不做 NFKC，保留原样。
     *  深挖七十七轮 D-166-01：NFKC 后再做同形字映射——西里尔/希腊
     *  与拉丁字母同形者（ОВЅ/Ο 等，复制粘贴/输入法误切键盘布局
     *  常见）映射回拉丁字母，十进制数字类别（Nd，含阿拉伯-印度
     *  U+0660–U+0669 与扩展阿拉伯-印度 U+06F0–U+06F9）映射回
     *  ASCII 数字；无拉丁同形字的西里尔/希腊字母不在映射表内，
     *  保留原样。自由文本不走此口径，保留原样。
     *  深挖七十八轮 D-167-01：补亚美尼亚/科普特同形字（Օօ/Ⲟⲟ）
     *  与连字符族（U+2010–U+2015/U+2212/U+2043/U+058A 归一 '-'，
     *  U+2011/U+FE58 经 NFKC 分解后同口径）；希腊月形 Sigma
     *  Ϲ U+03F9/ϲ U+03F2 形似 C/c，但 NFKC 先分解为 Σ/ς 使
     *  映射永不命中（Deep77 死代码），故在 NFKC 前映射 C/c；
     *  真 Σ U+03A3/ς U+03C2 无拉丁同形语义，保留原样不误伤。
     *  深挖七十九轮 D-168-01：补科普特其余同形字（ⲀⲂⲈⲎⲒⲠⲢⲤ
     *  ⲦⲨⲬ 大写与对应小写回拉丁，Ⲫ/ⲫ Fi 无拉丁同形归一希腊
     *  Φ/φ）、亚美尼亚 Ս/Տ/ո（形似 U/S/n）、切罗基 Ꭺ/Ꭰ/Ꮋ/Ꮐ
     *  （形似 A/D/H/G，Unicode confusables 口径）与分隔符族
     *  （斜杠 ⁄/∕、中点 ·/‧/・、长破折号 ⸺/⸻ 归一 '-'，
     *  片假名中点为中文输入法常见误输）。
     *  深挖八十轮 D-169-01：补切罗基 Ꮟ/Ꮎ/Ꮪ/Ꮯ（形似 b/O/S/C）、
     *  傈僳 ꓠ（形似 N）、加拿大原住民 ᐯ（形似 V）同形字
     *  （Unicode confusables 口径）与圆点分隔符族
     *  （•/∙/⋅/՝/⸱/╲/∖ 归一 '-'）。
     *  深挖八十一轮 D-170-01：补切罗基小写同形字（ꮟꮎꮪꮯꭰꮋꮐꭹ
     *  与大写同口径回 bOSCDHGA）与点分隔符族（․/‥/…/﹒ 归一
     *  '-'，NFKC 会分解为 ./../...，故在 NFKC 前映射为单个
     *  '-'；真句点 '.' 保留原样）。
     *  深挖八十二轮 D-171-01：补分隔符变体族（﹍/﹏/＿下划线变体、
     *  ∶/꞉冒号变体、；全角分号、｜/¦竖线变体、～/∼波浪变体归一
     *  '-'；NFKC 会分解为真 _/;/|/~ 的变体形在 NFKC 前映射，
     *  真下划线/分号/竖线/波浪/冒号为合法单号字符保留原样）与
     *  同形字 Ᏼ/Ꭵ/ꓭ/ᐠ（形似 B/i/C/'）。
     *  深挖八十三轮 D-172-01：补斜线/反斜线/冒号分隔符变体族
     *  （／/⧸斜线变体、＼/⧵反斜线变体、：/﹕全角/小冒号归一
     *  '-'；NFKC 会分解为真 / \ : 的变体形在 NFKC 前映射，
     *  真斜线/反斜线/冒号为合法单号字符保留原样）与同形字
     *  ꓬ/ᐟ/ᗷ/ꓮ（形似 Y/'/B/A）。
     *  深挖八十四轮 D-173-01：补弯引号/撇号分隔符族
     *  （‘’“”ʼ 及低位/反转引号、修饰撇号、prime、尖引号、
     *  直角引号、装饰引号归一 '-'，Word/聊天复制粘贴与中文
     *  输入法弯引号常见；双 prime ″/‶ NFKC 分解为两个
     *  prime，须在 NFKC 前归一单个 '-'，半角直角引号
     *  ｢｣ 经 NFKC 分解为「」后同口径命中；真引号 '/"
     *  与反引号 ` 为合法单号字符保留原样）。
     *  深挖八十五轮 D-174-01：补重音/声调修饰符与装饰引号
     *  分隔符族（ˈˊˋ˝ˉ˴ 重音/声调修饰符、❟❠ 装饰引号
     *  归一 '-'，拼音/音标复制粘贴与装饰排版常见；三重/
     *  四重 prime ‴/⁗ NFKC 分解为三个/四个 prime、双锐音符
     *  ˝ 分解为空格+组合符，须在 NFKC 前归一单个 '-'，
     *  不生成多连字符/空格；真引号 '/"
     *  与反引号 ` 保留原样）。
     *  深挖八十六轮 D-175-01：补其余修饰字母/声调符号
     *  分隔符族（˺˾˿ˀˁ˂˃˄˅ˆˇˌˍˎˏːˑ˒˓˔˕˖˗ 归一 '-'，
     *  拼音/音标复制粘贴常见；间距克隆符 ˘˙˚˛˜ NFKC
     *  分解为空格+组合符，须在 NFKC 前归一单个 '-'，
     *  不生成空格；真引号 '/" 与反引号 ` 保留原样）。
     *  深挖八十七轮 D-176-01：补其余修饰字母分隔符族
     *  （ʰʱʲʳʴʵʶʷʸ˞˟ˠˡˢˣˤ˥˦˧˨˩˪˫ˬ˭ˮ˯˰˱˲˳˵˶˷˸˹˺˻˼˽˾˿
     *  归一 '-'，拼音/音标复制粘贴常见；上标字母族
     *  ʰʱʲʳʴʵʶʷʸˠˡˢˣˤ NFKC 分解为普通字母，须在 NFKC
     *  前归一单个 '-'，不生成字母形；真引号 '/" 与反引号
     *  ` 保留原样。至此 Spacing Modifier Letters 块
     *  U+02B0–02FF 全覆盖）。
     *  深挖八十八轮 D-177-01：补组合附加符号分隔符族
     *  （U+0300–036F 归一 '-'，音标/拼音复制粘贴常见；须在
     *  NFKC 前映射，否则部分被不可见格式口径移除与真单互撞
     *  （OBS\u03001→OBS1）、部分与前字组合成 Ś/Ŝ/Ṡ/Ş 形
     *  拆单；U+034F 组合连接符为不可见填充维持移除口径
     *  不作分隔符。IPA 喉塞类 ʔʕʠʡʢ、᛫ 卢恩单点归一
     *  '-'；‗ 双低线 NFKC 分解为空格+组合双低线，须在
     *  NFKC 前归一单个 '-' 不生成空格；真引号 '/" 与反引号
     *  ` 保留原样）。
     *  深挖八十九轮 D-178-01：补组合附加符号扩展块分隔符族
     *  （补充块 U+1AB0–1AFF、扩展块 U+1DC0–1DFF、半组合符
     *  U+FE20–FE2F、符号组合符 U+20D0–20FF、西里尔组合符
     *  U+0483–0489 全段归一 '-'，原被 Mn/Me/Cn 不可见格式
     *  口径移除与真单互撞；卢恩标点 ᛬᛭ U+16EC/16ED、修饰
     *  声调字母 ꜀–ꜟ U+A700–A71F 归一 '-'；须在 NFKC/移除
     *  前映射。块内未分配保留码点（U+1ACF–1AFF、
     *  U+20F1–20FF）为组合记号预留、未来分配亦为组合记号，
     *  同口径先行归一防互撞；块外孤立未分配码点（如
     *  U+0378）无组合语义，维持 D-164-01 移除口径；真引号
     *  '/" 与反引号 ` 保留原样）。
     *  深挖九十轮 D-179-01：补各文字系统组合记号分隔符族
     *  （希伯来重音 U+0591–05BD、阿拉伯元音符
     *  U+064B–065F/U+0670、泰文记号 U+0E31–0E3A、乐谱
     *  组合符 U+1D165–1D172、高棉固有元音 U+17B4–17B5、
     *  科普特/天城文扩展组合符 U+2CEF–2CF1/U+A8E0–A8F1、
     *  古彼尔姆组合字母 U+10376–1037A、U+FB1E 全段归一
     *  '-'，原被 Mn/Me/Mc 不可见格式口径移除与真单互撞；
     *  并立通则：其余 Mn/Me/Mc 组合记号作身份字段内部
     *  字符一律归一 '-'，边缘维持填充去除；不可见格式符
     *  （U+034F、变体选择符 U+FE00–FE0F/U+E0100–E01EF、
     *  蒙古自由变体选择符 U+180B–180D、标签符
     *  U+E0020–E007F、词连接符 U+2060–2064）维持
     *  D-162-01/D-164-01 移除口径；真引号 '/" 与反引号
     *  ` 保留原样）。
     *  深挖九十一轮 D-180-01：枚举段组合记号边缘口径与
     *  通则统一——首个/末个内容字符之外的组合记号按填充
     *  去除（不再生成 -OBS-1 / -USD 首尾连字符），内部仍
     *  归一 '-'，纯组合记号视同缺失；可见分隔符（卢恩
     *  标点、修饰声调字母、双低线）边缘仍归一 '-'。另
     *  行/段分隔符 U+2028/U+2029 与 Ogham 空格 U+1680
     *  内部归一普通空格（与其余空白族经 NFKC 归一空格
     *  同口径），边缘去除，自由文本内部保留原样。
     *  深挖九十二轮 D-181-01：组合记号与既有分隔符相邻
     *  或双记号连写多生成一个 '-' 拆单（OBS-\u05B01→
     *  OBS--1、OBS\u05B0\u06521→OBS--1、记号贴下划线/
     *  斜线/空格两形、可见分隔符+记号边缘 --OBS-1）。
     *  裁定：内部组合记号串贴分隔符（真 - _ / \ : ; | ~
     *  ' " ` .、分隔符变体形、可见分隔符、空白）整串吸收
     *  不另生成 '-'，分隔符本身保留；不贴分隔符的记号串
     *  只生成单个 '-'；真双分隔符 OBS--1 为合法单号字符
     *  保留不折叠；自由文本保留原样。
     *  深挖九十三轮 D-182-01：半角片假名中点 U+FF65 与希腊
     *  ano teleia U+0387 单独归一 '-'（NFKC 分解为 U+30FB/
     *  U+00B7 后命中同形字表），但组合记号贴其前后时吸收
     *  判定看分解前原码点未命中、多生成一个 '-'
     *  （OBS\u05B0\uFF651→OBS--1）拆单；同族中点
     *  U+00B7/U+30FB/U+2027/U+16EB–16ED 均正确吸收。
     *  裁定：NFKC 分解后命中分隔符口径者（FF65/0387 及
     *  小连字符 U+FE63→'-'）吸收判定一并覆盖。逗号族
     *  一并裁定：真逗号/顿号/句号为合法单号字符保留原样
     *  （与真句点/分号/冒号同口径），但纳入分隔符族吸收
     *  口径——记号贴 , / ，U+FF0C / 、U+3001 / ､U+FF64 /
     *  ﹐U+FE50 / ﹑U+FE51 / 。U+3002 / ｡U+FF61 前后整串
     *  吸收，不再生成 OBS-,1 类形；全角/半角/小形经 NFKC
     *  归一真形（，→,、､→、、﹐→,、﹑→、、｡→。），
     *  真双逗号保留不折叠；自由文本保留原样。
     *  深挖九十四轮 D-183-01：小分号 U+FE54、全角引号
     *  U+FF02、小反斜线 U+FE68 单独作分隔符经 NFKC 归一
     *  真形 ; " \ 保留，但组合记号贴其前后时吸收判定看
     *  原码点未命中、多生成一个 '-'（OBS\u05B0\uFE541→
     *  OBS-;1、OBS\uFE54\u05B01→OBS;-1，引号/反斜线
     *  同型）拆单；同族全角/小形真分隔符均正确吸收。
     *  裁定：三符吸收判定一并覆盖（原表 U+FF22 全角字母
     *  B 系 U+FF02 笔误，一并更正免误撞）。标点族一并
     *  裁定：! # $ % & ( ) * + < = > ? @ [ ] ^ { } 为
     *  合法单号字符保留原样（与真句点/分号/逗号同口径），
     *  但纳入分隔符族吸收口径——记号贴其真形/全角形/
     *  小形前后整串吸收，不再生成 OBS-#1 类形；全角/小形
     *  经 NFKC 归一真形，真双标点保留不折叠；自由文本
     *  保留原样。
     *  深挖九十五轮 D-184-01：符号族 ©®°±×÷§¶†‡‰€£¥¢
     *  与全角货币符 U+FFE0/FFE1/FFE5、★✓→、倒问号
     *  U+00BF/倒叹号 U+00A1 单独作分隔符保留原样（全角
     *  货币符 NFKC 归一 ¢£¥），但组合记号贴其前后时吸收
     *  判定未覆盖、多生成一个 '-'（OBS\u05B0©1→OBS-©1、
     *  OBS©\u05B01→OBS©-1）拆单；倒问号/倒叹号与全角
     *  问号 U+FF1F 已吸收口径不一致。裁定：符号族纳入
     *  分隔符族吸收口径、本身保留真形——记号贴其前后整串
     *  吸收，不再生成 OBS-©1 类形；真双符号保留不折叠；
     *  自由文本保留原样。
     *  深挖九十六轮 D-185-01：其余符号族 ¤¬、货币符
     *  ₹₽₩₿₺、数学符 ∑√∞≈≠≤≥、装饰符 ☆✔✗♥♠♣♦♪、箭头
     *  ←↑↓↔⇒、‱‸※℮ 与全角 ￢ U+FFE2/￦ U+FFE6 单独作
     *  分隔符保留原样（全角 NFKC 归一 ¬₩），但组合记号贴
     *  其前后时吸收判定未覆盖、多生成一个 '-'
     *  （OBS\u05B0¤1→OBS-¤1、OBS¤\u05B01→OBS¤-1）拆单；
     *  ★✓→ 已吸收而 ☆✔✗ 与其余箭头未吸收、€£¥¢ 已吸收而
     *  其余货币符未吸收，口径不一致。另全角断线 ￤
     *  U+FFE4 单独归一 '-'（OBS￤1→OBS-1）但记号贴其前后
     *  生成双连字符 OBS--1；间距克隆符 ¨ U+00A8/¯ U+00AF/
     *  ´ U+00B4/¸ U+00B8/￣ U+FFE3 单独分解为空格
     *  （OBS 1）但记号贴其前后生成 OBS- 1/OBS -1。裁定：
     *  其余符号族纳入分隔符族吸收口径、本身保留真形——
     *  记号贴其前后整串吸收，不再生成 OBS-¤1 类形；全角
     *  断线/间距克隆符同口径归一单个 '-'、记号吸收不生成
     *  双连字符/空格形（间距克隆符 NFKC 分解为空格+组合
     *  符，须在 NFKC 前映射，同 ˘˙˚˛˜ 口径）；ªºµ²³¹ 与
     *  ™№ 等 NFKC 分解为字母数字者为内容字符不纳入吸收，
     *  记号贴其前仍生成单个 '-' 不互撞；真双符号保留不
     *  折叠；自由文本保留原样。
     *  深挖九十七轮 D-186-01：其余符号族（货币符 ₱₴₸₼₾、
     *  数学符 ∀∃∅∈∏∫∂∇∝∠∧∨∩∪⊂⊃⊆⊇⊕⊗⊥⋯、箭头
     *  ↖↗↘↙↩↪⇐⇑⇓⇔⤴⤵⬅⬆⬇、装饰符 ✂✉✏✒✖✚✜✝✠✡✢✣✤✥✦✧✩✪✈、
     *  几何符 ■□▲△◆◇○●◎⬛⬜⭐⭕、杂项符 ☀☁☂☃☎☔☕☢☦☪☮☯☸☺
     *  ♀♂♞♨♻♿⚓⚖⚙⚠⚡⚪⚫⚽⚾⛄⛅⛎⛏⛔⛩⛪⛲⛳⛵⛺⛽、技术符
     *  ⌘⌀⌚⏰⏩⏪⏫⏬⏭⏮⏱⏲⏳⏸⏹⏺⏻⏼⏽⏾⏿、〰〽㊗㊙）单独作分隔符
     *  保留原样，但组合记号贴其前后时吸收判定未覆盖、多
     *  生成一个 '-'（OBS\u05B0₱1→OBS-₱1、OBS₱\u05B01→
     *  OBS₱-1 类形）拆单；₹₽₩₿₺/∑√∞≈≠≤≥/☆✔✗♥♠♣♦♪/
     *  ←↑↓↔⇒ 已吸收而同族其余未吸收，口径不一致。裁定：
     *  符号族按 Unicode 通用类别 S 类通则（Sm/Sc/Sk/So）
     *  纳入分隔符族吸收口径、本身保留真形，免逐族枚举；
     *  〰 U+3030（Pd）/〽 U+303D（Po）非 S 类显式补入；
     *  ㊗㊙ 经 NFKC 归一祝/秘、吸收判定同覆盖。NFKC 分解
     *  含 ASCII 字母数字者（™№Ⓐⓐ℃㎡ªº 等）为内容字符
     *  不纳入，记号贴其前仍生成单个 '-' 不互撞；不可见
     *  符号 U+FFFD 维持移除口径不吸收；真双符号保留不
     *  折叠；自由文本保留原样。
     *  深挖九十八轮 D-187-01：CJK 括号 〈〉《》【】〔〕
     *  〖〗〘〙〚〛、Po ⁎⁑⁂⁓、Pc ⁀⁔‿ 单独作分隔符
     *  保留原样，但组合记号贴其前后时吸收判定未覆盖、多
     *  生成一个 '-'（OBS\u05B0〈1→OBS-〈1、OBS〈\u05B01→
     *  OBS〈-1 类形）拆单；「」『』 已吸收而其余 CJK 括号
     *  未吸收，口径不一致。裁定：标点族按 Unicode 通用
     *  类别 P 类通则（Pc/Pd/Ps/Pe/Pi/Pf/Po）纳入分隔符族
     *  吸收口径、本身保留真形，免逐族枚举；NFKC 分解含
     *  ASCII 字母数字者为内容字符不纳入、不可见符维持
     *  移除口径不吸收，同 S 类通则例外；真双标点保留不
     *  折叠；自由文本保留原样。
     *  深挖九十九轮 D-188-01：不可见格式符（Cf U+200D 等、
     *  Cc U+0001、Co U+E000、Cn U+0378、U+FFFD/U+115F/
     *  U+2800）夹在组合记号串与分隔符之间时吸收判定不
     *  透明、多生成一个 '-'（OBS\u05B5<不可见>〈1→OBS-〈1、
     *  OBS〈<不可见>\u05B51→OBS〈-1、OBS\u05B5<不可见>-1→
     *  OBS--1 类形）拆单；不可见记号 U+FE0F/U+034F/U+180B
     *  已透明吸收，口径不一致。裁定：记号串相邻判定对全部
     *  isInvisibleFormat 不可见符透明（isTransparentInvisible，
     *  身份组合记号本身除外）——其本身维持移除口径、仅不
     *  打断吸收相邻性；内容字符仍不纳入吸收（记号+不可见+
     *  ™ 仍生成单个 '-'）、真双分隔符保留不折叠；自由文本
     *  保留原样。
     *  深挖一百轮 D-189-01：斜线/反斜线/竖线变体族
     *  （⧶ U+29F6/⧷ U+29F7/╱ U+2571/⧺ U+29FA/
     *  ⧻ U+29FB/⧹ U+29F9 与双竖线 ‖ U+2016/❘ U+2758/
     *  ❙ U+2759/❚ U+275A/∣ U+2223/∥ U+2225/⎸ U+23B8/
     *  ⎹ U+23B9）单独作分隔符保留原样，与同族 ⧸⧵╲⁄∕¦
     *  已归一 '-' 口径不一致、变体写法拆单。裁定变体族补
     *  映射归一 '-'（homoglyphToLatin，NFKC 均不分解）；
     *  真斜线/反斜线/竖线保留原样、真双分隔符保留不
     *  折叠；自由文本保留原样。
     *  深挖一百零一轮 D-190-01：斜线/竖线同族残余变体
     *  （⫽ U+2AFD/⫻ U+2AFB/∤ U+2224/∦ U+2226/
     *  ⏐ U+23D0/⎮ U+23AE/ǀ U+01C0/ǁ U+01C1/
     *  ǂ U+01C2/╳ U+2573）单独作分隔符保留原样，与
     *  同族 ⧶⧷╱⧺⧻⧹‖❘❙❚∣∥⎸⎹ 及 ⧸⧵╲⁄∕¦ 已归一
     *  '-' 口径不一致、变体写法拆单。裁定残余变体族
     *  补映射归一 '-'（homoglyphToLatin，NFKC 均不
     *  分解）；真斜线/反斜线/竖线保留原样、真双分隔符
     *  保留不折叠；自由文本保留原样。
     *  深挖一百零二轮 D-191-01：斜线/竖线同族残余变体
     *  （ǃ U+01C3/⫼ U+2AFC/⫴ U+2AF4/⦀ U+2980/
     *  ⫾ U+2AFE/⫿ U+2AFF/⎪ U+23AA/⦙ U+2999/
     *  ⦚ U+299A/⟋ U+27CB/⟍ U+27CD）单独作分隔符
     *  保留原样，与同族 ⫽⫻∤∦⏐⎮ǀǁǂ╳ 及
     *  ⧶⧷╱⧺⧻⧹‖❘❙❚∣∥⎸⎹、⧸⧵╲⁄∕¦ 已归一 '-'
     *  口径不一致、变体写法拆单。裁定残余变体族补映射
     *  归一 '-'（homoglyphToLatin，NFKC 均不分解）；
     *  真斜线/反斜线/竖线保留原样、真双分隔符保留不
     *  折叠；自由文本保留原样。 */
    static String normalizeIdentity(String s) {
        if (s == null) {
            return null;
        }
        // Ϲ/ϲ 须 NFKC 前映射（D-167-01）：NFKC 会先分解为 Σ/ς。
        // 点分隔符 ․/‥/…/﹒ 同理（D-170-01）：NFKC 分解为
        // ./../... 后与真句点不可分，故 NFKC 前归一单个 '-'。
        // 下划线/分号/竖线/波浪变体形同理（D-171-01）：NFKC
        // 分解为真 _/;/|/~ 后与真形不可分，故 NFKC 前归一 '-'；
        // 真下划线等合法单号字符保留原样。
        // 斜线/反斜线/冒号变体形同理（D-172-01）：／＼：﹕
        // NFKC 分解为真 / \ : 后与真形不可分，故 NFKC 前归一
        // '-'；真斜线/反斜线/冒号保留原样。
        // 双 prime ″/‶ 同理（D-173-01）：NFKC 分解为两个
        // prime，故 NFKC 前归一单个 '-'，不生成双连字符。
        // 三重/四重 prime ‴/⁗ 同理（D-174-01）：NFKC 分解
        // 为三个/四个 prime，故 NFKC 前归一单个 '-'；双锐音符
        // ˝ NFKC 分解为空格+组合双锐音符，亦须 NFKC 前映射。
        // 间距克隆符 ˘˙˚˛˜ 同理（D-175-01）：NFKC 分解为
        // 空格+组合符，故 NFKC 前归一单个 '-'，不生成空格。
        // 上标修饰字母 ʰʱʲʳʴʵʶʷʸˠˡˢˣˤ 同理（D-176-01）：
        // NFKC 分解为普通字母 h/ɦ/j/r/ɹ/ɻ/ʁ/w/y/ɣ/l/s/x/ʕ
        // 后与真字母不可分，故 NFKC 前归一单个 '-'；真字母
        // 保留原样。
        // 组合附加符号 U+0300–036F 同理（D-177-01）：NFKC
        // 部分与前字组合（S+U+0301→Ś）拆单、部分留 Mn 类
        // 被不可见格式口径移除（OBS+U+0300+1→OBS1）与真单
        // 互撞，故 NFKC 前逐个归一单个 '-'；U+034F 组合
        // 连接符为不可见填充（D-162-01），维持移除不映射。
        // 双低线 ‗ NFKC 分解为空格+组合双低线，亦须 NFKC
        // 前归一单个 '-'，不生成空格。
        // 组合附加符号扩展块同理（D-178-01）：补充块
        // U+1AB0–1AFF、扩展块 U+1DC0–1DFF、半组合符
        // U+FE20–FE2F、符号组合符 U+20D0–20FF、西里尔
        // 组合符 U+0483–0489 为 Mn/Me 类、块内未分配保留
        // 码点为 Cn 类，均会被不可见格式口径移除与真单
        // 互撞（OBS+U+1AB0+1→OBS1），故 NFKC/移除前全段
        // 逐个归一单个 '-'；卢恩标点 ᛬᛭（U+16EC/16ED）与
        // 修饰声调字母 ꜀–ꜟ（U+A700–A71F）同口径一并映射。
        // 块外孤立未分配码点（如 U+0378）维持移除口径。
        // 各文字系统组合记号同理（D-179-01）：希伯来重音
        // U+0591–05BD、阿拉伯元音符 U+064B–065F/U+0670、
        // 泰文记号 U+0E31–0E3A、乐谱组合符 U+1D165–1D172、
        // 高棉固有元音 U+17B4–17B5、科普特/天城文扩展组合符
        // U+2CEF–2CF1/U+A8E0–A8F1、古彼尔姆组合字母
        // U+10376–1037A、U+FB1E 全段（含段内未分配保留码点，
        // 同 D-178-01 块内口径）NFKC/移除前归一单个 '-'；
        // 并立通则：其余 Mn/Me/Mc 组合记号作身份字段内部
        // （非边缘）字符一律归一 '-'，不再逐文字系统枚举，
        // 边缘组合记号维持 D-164-01 填充去除。不可见格式符
        // 维持移除口径（裁定）：U+034F 组合连接符、变体选择符
        // U+FE00–FE0F/U+E0100–E01EF、蒙古自由变体选择符
        // U+180B–180D 为不可见填充非可见分隔符，标签符
        // U+E0020–E007F、词连接符 U+2060–2064 为 Cf 类，
        // 均不映射、由不可见格式口径移除。
        // 枚举段组合记号边缘统一（D-180-01）：枚举段此前无条件
        // 归一 '-'，首/尾记号生成 -OBS-1 / -USD，与通则边缘
        // 填充去除不一致。改与通则同口径：仅内容字符之间
        // （内部）归一 '-'，边缘按填充去除、纯记号视同缺失；
        // 段内 Lo/So 类（泰文 U+0E32/0E33、乐谱 U+1D16A–16C）
        // 非不可见格式，后段移除口径去不掉，须在此显式去除，
        // 且不算内容字符。可见分隔符（卢恩标点 U+16EC/16ED、
        // 修饰声调字母 U+A700–A71F、双低线 U+2017）非组合
        // 记号，边缘仍归一 '-'，与弯引号等分隔符同口径。
        int firstContent = -1;
        int lastContent = -1;
        for (int i = 0; i < s.length();) {
            int cp = s.codePointAt(i);
            if (!isUnicodeWhitespace(cp)
                    && !isEnumeratedCombiningMark(cp)) {
                if (firstContent < 0) {
                    firstContent = i;
                }
                lastContent = i;
            }
            i += Character.charCount(cp);
        }
        // 记号串吸收（D-181-01）：内部组合记号串贴分隔符（真
        // 分隔符/变体形/可见分隔符/空白）时整串吸收不另生成
        // '-'（OBS-\u05B01、OBS\u05B0_1、OBS \u05B01 与单
        // 分隔符写法同单），不贴分隔符的记号串只生成单个 '-'
        // （双记号 OBS\u05B0\u06521→OBS-1）；真双分隔符
        // OBS--1 为合法单号字符保留不折叠。不可见符（不可见
        // 记号与全部 isInvisibleFormat 格式符，D-188-01）对
        // 相邻判定透明、维持移除。
        int[] cps = s.codePoints().toArray();
        int[] offsets = new int[cps.length];
        for (int k = 0, pos = 0; k < cps.length; k++) {
            offsets[k] = pos;
            pos += Character.charCount(cps[k]);
        }
        StringBuilder combiningMapped = null;
        for (int k = 0; k < cps.length; k++) {
            int cp = cps[k];
            boolean internal = offsets[k] > firstContent
                    && offsets[k] < lastContent;
            if (isVisibleSeparator(cp)) {
                if (combiningMapped == null) {
                    combiningMapped = new StringBuilder(s.length())
                            .append(s, 0, offsets[k]);
                }
                combiningMapped.append('-');
            } else if (isIdentityCombiningMark(cp)) {
                if (combiningMapped == null) {
                    combiningMapped = new StringBuilder(s.length())
                            .append(s, 0, offsets[k]);
                }
                int prev = k - 1;
                while (prev >= 0 && isTransparentInvisible(cps[prev])) {
                    prev--;
                }
                boolean runStart = prev < 0
                        || !isIdentityCombiningMark(cps[prev]);
                if (runStart && internal) {
                    int next = k + 1;
                    while (next < cps.length
                            && (isIdentityCombiningMark(cps[next])
                                    || isTransparentInvisible(cps[next]))) {
                        next++;
                    }
                    boolean absorbed = (prev >= 0
                            && isSeparatorLike(cps[prev]))
                            || (next < cps.length
                                    && isSeparatorLike(cps[next]));
                    if (!absorbed) {
                        combiningMapped.append('-');
                    }
                }
                // 边缘记号（D-180-01）、贴分隔符记号串与串内
                // 后续记号均吸收去除，不生成连字符
            } else if (combiningMapped != null) {
                combiningMapped.appendCodePoint(cp);
            }
        }
        String s1 = combiningMapped == null ? s
                : combiningMapped.toString();
        String preMapped = s1.replace('Ϲ', 'C').replace('ϲ', 'c')
                .replace('ʰ', '-').replace('ʱ', '-')
                .replace('ʲ', '-').replace('ʳ', '-')
                .replace('ʴ', '-').replace('ʵ', '-')
                .replace('ʶ', '-').replace('ʷ', '-')
                .replace('ʸ', '-').replace('ˠ', '-')
                .replace('ˡ', '-').replace('ˢ', '-')
                .replace('ˣ', '-').replace('ˤ', '-')
                .replace('″', '-').replace('‶', '-')
                .replace('‴', '-').replace('⁗', '-')
                .replace('˝', '-')
                .replace('˘', '-').replace('˙', '-')
                .replace('˚', '-').replace('˛', '-')
                .replace('˜', '-')
                // 间距克隆符 ¨¯´¸￣ 同理（D-185-01）：NFKC
                // 分解为空格+组合符，故 NFKC 前归一单个 '-'，
                // 不生成空格形；记号贴其前后由 isSeparatorLike
                // 吸收，不生成双连字符。
                .replace('¨', '-').replace('¯', '-')
                .replace('´', '-').replace('¸', '-')
                .replace('￣', '-')
                .replace('․', '-').replace('‥', '-')
                .replace('…', '-').replace('﹒', '-')
                .replace('﹍', '-').replace('﹏', '-')
                .replace('＿', '-').replace('；', '-')
                .replace('｜', '-').replace('～', '-')
                .replace('／', '-').replace('＼', '-')
                .replace('：', '-').replace('﹕', '-')
                // 行/段分隔符与 Ogham 空格（D-180-01）：NFKC 无
                // 分解、内部原样保留，与 NBSP 等空白族经 NFKC
                // 归一普通空格不一致，故显式归一普通空格；
                // 边缘由 stripUnicodeWhitespace 去除。
                .replace('\u2028', ' ').replace('\u2029', ' ')
                .replace('\u1680', ' ');
        String stripped = stripUnicodeWhitespace(
                java.text.Normalizer.normalize(preMapped,
                        java.text.Normalizer.Form.NFKC));
        StringBuilder sb = null;
        for (int i = 0; i < stripped.length();) {
            int cp = stripped.codePointAt(i);
            int width = Character.charCount(cp);
            int mapped = homoglyphToLatin(cp);
            if (isInvisibleFormat(cp)) {
                if (sb == null) {
                    sb = new StringBuilder(stripped.length()).append(stripped, 0, i);
                }
            } else if (mapped != cp) {
                if (sb == null) {
                    sb = new StringBuilder(stripped.length()).append(stripped, 0, i);
                }
                sb.appendCodePoint(mapped);
            } else if (sb != null) {
                sb.appendCodePoint(cp);
            }
            i += width;
        }
        return sb == null ? stripped : sb.toString();
    }

    /** 同形字映射（深挖七十七轮 D-166-01、七十八轮 D-167-01、
     *  七十九轮 D-168-01、八十轮 D-169-01、八十一轮 D-170-01、
     *  八十二轮 D-171-01、八十三轮 D-172-01、八十四轮 D-173-01、
     *  八十五轮 D-174-01、八十六轮 D-175-01、八十七轮
     *  D-176-01、八十八轮 D-177-01、八十九轮 D-178-01）：
     *  西里尔/希腊/亚美尼亚/
     *  科普特/切罗基/傈僳/加拿大原住民同形字母回拉丁字母、Nd
     *  十进制数字回 ASCII 数字、连字符与分隔符族归一 '-'；
     *  其余原样返回。
     *  Ϲ/ϲ 不在此表（NFKC 前已映射，见 normalizeIdentity）。 */
    private static int homoglyphToLatin(int cp) {
        if (Character.getType(cp) == Character.DECIMAL_DIGIT_NUMBER) {
            int value = Character.getNumericValue(cp);
            if (value >= 0 && value <= 9) {
                return '0' + value;
            }
        }
        return switch (cp) {
            // 西里尔大写同形字
            case 0x0410 -> 'A'; // А
            case 0x0412 -> 'B'; // В
            case 0x0421 -> 'C'; // С
            case 0x0415 -> 'E'; // Е
            case 0x041D, 0x04BA -> 'H'; // Н / Һ
            case 0x041A -> 'K'; // К
            case 0x041C -> 'M'; // М
            case 0x041E -> 'O'; // О
            case 0x0420 -> 'P'; // Р
            case 0x0422 -> 'T'; // Т
            case 0x0425 -> 'X'; // Х
            case 0x0405 -> 'S'; // Ѕ
            case 0x0406, 0x04C0 -> 'I'; // І / Ӏ
            case 0x0408 -> 'J'; // Ј
            // 西里尔小写同形字（含小写大写形 в/н/к/м/т）
            case 0x0430 -> 'a'; // а
            case 0x0432 -> 'b'; // в
            case 0x0435 -> 'e'; // е
            case 0x043D, 0x04BB -> 'h'; // н / һ
            case 0x043A -> 'k'; // к
            case 0x043C -> 'm'; // м
            case 0x043E -> 'o'; // о
            case 0x0440 -> 'p'; // р
            case 0x0441 -> 'c'; // с
            case 0x0442 -> 't'; // т
            case 0x0445 -> 'x'; // х
            case 0x0443 -> 'y'; // у
            case 0x0455 -> 's'; // ѕ
            case 0x0456 -> 'i'; // і
            case 0x0458 -> 'j'; // ј
            // 希腊大写同形字
            case 0x0391 -> 'A'; // Α
            case 0x0392 -> 'B'; // Β
            case 0x0395 -> 'E'; // Ε
            case 0x0396 -> 'Z'; // Ζ
            case 0x0397 -> 'H'; // Η
            case 0x0399 -> 'I'; // Ι
            case 0x039A -> 'K'; // Κ
            case 0x039C -> 'M'; // Μ
            case 0x039D -> 'N'; // Ν
            case 0x039F -> 'O'; // Ο
            case 0x03A1 -> 'P'; // Ρ
            case 0x03A4 -> 'T'; // Τ
            case 0x03A7 -> 'X'; // Χ
            case 0x03A5 -> 'Y'; // Υ
            // 希腊小写同形字
            case 0x03B1 -> 'a'; // α
            case 0x03BF -> 'o'; // ο
            case 0x03C1 -> 'p'; // ρ
            case 0x03BD -> 'v'; // ν
            case 0x03C7 -> 'x'; // χ
            case 0x03B9 -> 'i'; // ι
            case 0x03C5, 0x03BC -> 'u'; // υ / μ
            case 0x03BA -> 'k'; // κ
            case 0x03C4 -> 't'; // τ
            // 亚美尼亚/科普特同形字（深挖七十八轮 D-167-01）
            case 0x0555, 0x2C9E -> 'O'; // Օ / Ⲟ
            case 0x0585, 0x2C9F -> 'o'; // օ / ⲟ
            // 科普特其余同形字（深挖七十九轮 D-168-01）：大写
            case 0x2C80 -> 'A'; // Ⲁ
            case 0x2C82 -> 'B'; // Ⲃ
            case 0x2C88 -> 'E'; // Ⲉ
            case 0x2C8E -> 'H'; // Ⲏ
            case 0x2C92 -> 'I'; // Ⲓ
            case 0x2CA0, 0x2CA2 -> 'P'; // Ⲡ Pi / Ⲣ Ro 均形似 P
            case 0x2CA4 -> 'C'; // Ⲥ
            case 0x2CA6 -> 'T'; // Ⲧ
            case 0x2CA8 -> 'Y'; // Ⲩ
            case 0x2CAA -> 0x03A6; // Ⲫ Fi 无拉丁同形，归一希腊 Φ
            case 0x2CAC -> 'X'; // Ⲭ
            // 科普特小写同形字（深挖七十九轮 D-168-01）
            case 0x2C81 -> 'a'; // ⲁ
            case 0x2C83 -> 'b'; // ⲃ
            case 0x2C89 -> 'e'; // ⲉ
            case 0x2C8F -> 'h'; // ⲏ
            case 0x2C93 -> 'i'; // ⲓ
            case 0x2CA1, 0x2CA3 -> 'p'; // ⲡ / ⲣ
            case 0x2CA5 -> 'c'; // ⲥ
            case 0x2CA7 -> 't'; // ⲧ
            case 0x2CA9 -> 'y'; // ⲩ
            case 0x2CAB -> 0x03C6; // ⲫ 归一希腊 φ
            case 0x2CAD -> 'x'; // ⲭ
            // 亚美尼亚其余同形字（深挖七十九轮 D-168-01）
            case 0x054D -> 'U'; // Ս
            case 0x054F -> 'S'; // Տ
            case 0x0578 -> 'n'; // ո
            // 切罗基同形字（深挖七十九轮 D-168-01，Unicode
            // confusables 口径：Ꭺ 形似 A、Ꭰ 形似 D、Ꮋ 形似 H、
            // Ꮐ 形似 G）
            case 0x13AA -> 'A'; // Ꭺ
            case 0x13A0 -> 'D'; // Ꭰ
            case 0x13BB -> 'H'; // Ꮋ
            case 0x13C0 -> 'G'; // Ꮐ
            // 切罗基/傈僳/加拿大原住民其余同形字（深挖八十轮
            // D-169-01，Unicode confusables 口径：Ꮟ 形似 b、
            // Ꮎ 形似 O、Ꮪ 形似 S、Ꮯ 形似 C、ꓠ 形似 N、
            // ᐯ 形似 V）
            case 0x13CF -> 'b'; // Ꮟ
            case 0x13BE -> 'O'; // Ꮎ
            case 0x13DA -> 'S'; // Ꮪ
            case 0x13DF -> 'C'; // Ꮯ
            case 0xA4E0 -> 'N'; // ꓠ
            case 0x142F -> 'V'; // ᐯ
            // 切罗基小写同形字（深挖八十一轮 D-170-01）：与大写
            // 同口径，ꮟ/ꮎ/ꮪ/ꮯ/ꭰ/ꮋ/ꮐ/ꭹ 回 bOSCDHGA
            case 0xAB9F -> 'b'; // ꮟ
            case 0xAB8E -> 'O'; // ꮎ
            case 0xABAA -> 'S'; // ꮪ
            case 0xABAF -> 'C'; // ꮯ
            case 0xAB70 -> 'D'; // ꭰ
            case 0xAB8B -> 'H'; // ꮋ
            case 0xAB90 -> 'G'; // ꮐ
            case 0xAB79 -> 'A'; // ꭹ
            // 切罗基/傈僳/加拿大原住民其余同形字（深挖八十二轮
            // D-171-01：Ᏼ 形似 B、Ꭵ 形似 i、ꓭ 形似 C、
            // ᐠ 形似 '）
            case 0x13F4 -> 'B'; // Ᏼ
            case 0x13A5 -> 'i'; // Ꭵ
            case 0xA4ED -> 'C'; // ꓭ
            case 0x1420 -> '\''; // ᐠ
            // 傈僳/加拿大原住民其余同形字（深挖八十三轮
            // D-172-01：ꓬ 形似 Y、ᐟ 形似 '、ᗷ 形似 B、
            // ꓮ 形似 A，Unicode confusables 口径）
            case 0xA4EC -> 'Y'; // ꓬ
            case 0x141F -> '\''; // ᐟ
            case 0x15F7 -> 'B'; // ᗷ
            case 0xA4EE -> 'A'; // ꓮ
            // 斜线/反斜线分隔符变体归一 '-'（深挖八十三轮
            // D-172-01）：⧸ big solidus / ⧵ reverse solidus
            // operator；／＼：﹕ 的 NFKC 分解变体形在 NFKC 前
            // 已映射（见 normalizeIdentity），真 / \ : 保留原样。
            case 0x29F8, 0x29F5 -> '-';
            // 斜线/反斜线/竖线变体族归一 '-'（深挖一百轮
            // D-189-01）：⧶ solidus with overbar / ⧷ reverse
            // solidus with horizontal stroke / ╱ box drawings
            // diagonal / ⧺ double plus / ⧻ triple plus /
            // ⧹ big reverse solidus 与双竖线 ‖ double vertical
            // line / ❘❙❚ vertical bar / ∣ divides /
            // ∥ parallel to / ⎸⎹ vertical box line；同族
            // ⧸⧵╲⁄∕¦ 已归一（见上/下表），本族 NFKC 均不
            // 分解、直接映射；真斜线/反斜线/竖线保留原样，
            // 真双分隔符保留不折叠。
            case 0x29F6, 0x29F7, 0x2571, 0x29FA, 0x29FB, 0x29F9,
                    0x2016, 0x2758, 0x2759, 0x275A,
                    0x2223, 0x2225, 0x23B8, 0x23B9 -> '-';
            // 斜线/竖线同族残余变体归一 '-'（深挖一百零一轮
            // D-190-01）：⫽ double solidus operator / ⫻ triple
            // solidus binary relation / ∤ does not divide /
            // ∦ not parallel to / ⏐ vertical line extension /
            // ⎮ integral extension / ǀǁǂ click 字母（形似
            // 竖线）/ ╳ box drawings light diagonal cross；
            // 同族 ⧶⧷╱⧺⧻⧹‖❘❙❚∣∥⎸⎹ 与 ⧸⧵╲⁄∕¦ 已归一
            // （见上/下表），本族 NFKC 均不分解、直接映射；
            // 真斜线/反斜线/竖线保留原样，真双分隔符保留
            // 不折叠。
            case 0x2AFD, 0x2AFB, 0x2224, 0x2226, 0x23D0,
                    0x23AE, 0x01C0, 0x01C1, 0x01C2, 0x2573 -> '-';
            // 斜线/竖线同族残余变体归一 '-'（深挖一百零二轮
            // D-191-01）：ǃ retroflex click（ǀǁǂ 同族）/
            // ⫼ large triple vertical bar / ⫴ triple vertical
            // bar relation / ⦀ triple vertical bar delimiter /
            // ⫾ white vertical bar / ⫿ n-ary white vertical
            // bar / ⎪ curly bracket extension（⎮ 同族）/
            // ⦙ dotted fence / ⦚ vertical zigzag line /
            // ⟋ rising diagonal / ⟍ falling diagonal；同族
            // ⫽⫻∤∦⏐⎮ǀǁǂ╳ 与 ⧶⧷╱⧺⧻⧹‖❘❙❚∣∥⎸⎹ 及
            // ⧸⧵╲⁄∕¦ 已归一（见上/下表），本族 NFKC 均不
            // 分解、直接映射；真斜线/反斜线/竖线保留原样，
            // 真双分隔符保留不折叠。
            case 0x01C3, 0x2AFC, 0x2AF4, 0x2980, 0x2AFE, 0x2AFF,
                    0x23AA, 0x2999, 0x299A, 0x27CB, 0x27CD -> '-';
            // 弯引号/撇号分隔符族归一 '-'（深挖八十四轮
            // D-173-01）：‘’‚‛“”„‟ 弯引号、ʼʹʻʽ 修饰撇号、
            // ′‵ prime、‹›«» 尖引号、「」『』 直角引号
            // （半角 ｢｣ 经 NFKC 分解为「」后同口径命中）、
            // ❛❜❝❞ 装饰引号；双 prime ″/‶ 的 NFKC 分解
            // 变体形在 NFKC 前已映射（见 normalizeIdentity），
            // 真引号 '/" 与反引号 ` 保留原样。
            case 0x2018, 0x2019, 0x201A, 0x201B, 0x201C, 0x201D,
                    0x201E, 0x201F, 0x02BC, 0x02B9, 0x02BB, 0x02BD,
                    0x2032, 0x2035, 0x2039, 0x203A, 0x00AB, 0x00BB,
                    0x300C, 0x300D, 0x300E, 0x300F,
                    0x275B, 0x275C, 0x275D, 0x275E -> '-';
            // 重音/声调修饰符与装饰引号分隔符族归一 '-'（深挖
            // 八十五轮 D-174-01）：ˈ 重音标记 / ˊ 锐音符 /
            // ˋ 钝音符 / ˝ 双锐音符 / ˉ 长音符 / ˴ 中钝音符、
            // ❟❠ 装饰低位逗号引号；三重/四重 prime ‴/⁗ 与
            // 双锐音符 ˝ 的 NFKC 分解变体形在 NFKC 前已映射
            // （见 normalizeIdentity），真引号 '/" 与反引号
            // ` 保留。
            case 0x02C8, 0x02CA, 0x02CB, 0x02C9, 0x02F4,
                    0x275F, 0x2760 -> '-';
            // 其余修饰字母/声调符号分隔符族归一 '-'（深挖
            // 八十六轮 D-175-01）：˺ 双 prime 修饰字母 /
            // ˾˿ 半环 / ˀˁ 喉塞音 / ˂˃˄˅ 箭头头 / ˆ 扬抑符 /
            // ˇ 抑扬符 / ˌˍ 低位重音/长音 / ˎˏ 低位钝/锐音 /
            // ːˑ 三角冒号 / ˒˓˔˕˖˗ 半环/丁字/加减号修饰字母；
            // 间距克隆符 ˘˙˚˛˜ 的 NFKC 分解变体形在 NFKC 前
            // 已映射（见 normalizeIdentity），真引号 '/" 与
            // 反引号 ` 保留。
            case 0x02BA, 0x02BE, 0x02BF, 0x02C0, 0x02C1,
                    0x02C2, 0x02C3, 0x02C4, 0x02C5, 0x02C6, 0x02C7,
                    0x02CC, 0x02CD, 0x02CE, 0x02CF,
                    0x02D0, 0x02D1, 0x02D2, 0x02D3,
                    0x02D4, 0x02D5, 0x02D6, 0x02D7 -> '-';
            // 其余修饰字母分隔符族归一 '-'（深挖八十七轮
            // D-176-01）：˞˟ 卷舌钩/交叉重音、˥˦˧˨˩˪˫ 声调条、
            // ˬ˭ˮ 浊音/不送气/双撇号、˯˰˱˲˳ 低位箭头头/环、
            // ˵˶˷˸˹˺˻˼˽˾˿ 中位双重音/低位波浪/升位冒号/
            // 高低调起止/架子/低位左箭头；上标字母族
            // ʰʱʲʳʴʵʶʷʸˠˡˢˣˤ 的 NFKC 分解变体形在 NFKC 前
            // 已映射（见 normalizeIdentity），真引号 '/" 与
            // 反引号 ` 保留。至此 Spacing Modifier Letters 块
            // U+02B0–02FF 全覆盖。
            case 0x02DE, 0x02DF,
                    0x02E5, 0x02E6, 0x02E7, 0x02E8, 0x02E9,
                    0x02EA, 0x02EB, 0x02EC, 0x02ED, 0x02EE,
                    0x02EF, 0x02F0, 0x02F1, 0x02F2, 0x02F3,
                    0x02F5, 0x02F6, 0x02F7, 0x02F8, 0x02F9,
                    0x02FA, 0x02FB, 0x02FC, 0x02FD, 0x02FE,
                    0x02FF -> '-';
            // IPA 喉塞类/卢恩单点分隔符族归一 '-'（深挖八十八轮
            // D-177-01）：ʔ glottal stop / ʕ pharyngeal voiced
            // fricative / ʠ q with hook / ʡ glottal stop with
            // stroke / ʢ reversed glottal stop with stroke、
            // ᛫ runic single punctuation；组合附加符号
            // U+0300–036F 与双低线 ‗ 的 NFKC 组合/分解变体形
            // 在 NFKC 前已映射（见 normalizeIdentity），真引号
            // '/" 与反引号 ` 保留。
            case 0x0294, 0x0295, 0x02A0, 0x02A1, 0x02A2,
                    0x16EB -> '-';
            // 冒号/竖线/波浪分隔符变体归一 '-'（深挖八十二轮
            // D-171-01）：∶ ratio / ꞉ modifier letter colon /
            // ¦ broken bar / ∼ tilde operator；下划线/分号/竖线/
            // 波浪的 NFKC 分解变体形在 NFKC 前已映射（见
            // normalizeIdentity），真 _/;/|/~/: 保留原样。
            case 0x2236, 0xA789, 0x00A6, 0x223C -> '-';
            // 圆点/斜杠分隔符族归一 '-'（深挖八十轮 D-169-01）：
            // • bullet / ∙ bullet operator / ⋅ dot operator /
            // ՝ 亚美尼亚逗号 / ⸱ word separator middle dot /
            // ╲ box drawings diagonal / ∖ set minus
            case 0x2022, 0x2219, 0x22C5, 0x055D, 0x2E31,
                    0x2572, 0x2216 -> '-';
            // 分隔符族归一 '-'（深挖七十九轮 D-168-01）：斜杠
            // ⁄ fraction slash / ∕ division slash，中点 · middle
            // dot / ‧ hyphenation point / ・ 片假名中点（中文
            // 输入法常见），长破折号 ⸺ two-em / ⸻ three-em dash
            case 0x2044, 0x2215, 0x00B7, 0x2027, 0x30FB,
                    0x2E3A, 0x2E3B -> '-';
            // 连字符族归一 '-'（深挖七十八轮 D-167-01）：hyphen/
            // figure dash/en dash/em dash/horizontal bar/minus/
            // hyphen bullet/亚美尼亚连字符；U+2011 不换行连字符
            // 与 U+FE58 小 em dash 经 NFKC 分解为 U+2010/U+2014
            // 后同口径命中，不单列。
            case 0x2010, 0x2012, 0x2013, 0x2014, 0x2015,
                    0x2212, 0x2043, 0x058A -> '-';
            default -> cp;
        };
    }

    /** 身份字段文本（深挖七十三轮 D-162-01）：text() 边缘归一后
     *  再去内部不可见格式字符；纯格式字符归一为空 → null。 */
    private static String textIdentity(JsonNode n, String field) {
        String v = text(n, field);
        if (v == null) {
            return null;
        }
        String normalized = normalizeIdentity(v);
        return normalized.isEmpty() ? null : normalized;
    }

    private static BigDecimal decimal(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isNumber() ? v.decimalValue() : null;
    }
}
