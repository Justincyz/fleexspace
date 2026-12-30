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
                String outboundNo = text(r, "outboundOrderNo");
                BigDecimal amount = decimal(r, "amount");
                String currency = text(r, "currency");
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
                    fees.add(new LingxingFee(outboundNo, text(r, "referenceNo"),
                            text(r, "feeType"), amount, currency));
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
        String outboundNo = text(n, "outboundOrderNo");
        String referenceNo = text(n, "referenceNo");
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
                lines.add(new PushLine(text(it, "sku"), it.path("qty").asInt(
                        it.path("quantity").asInt(0)), text(it, "productName"),
                        null, null, null, null,
                        decimal(it, "declaredPrice")));
            }
        }
        JsonNode addr = n.path("receiver");
        return new PushOrderCommand(
                outboundNo != null ? outboundNo : referenceNo, identity,
                referenceNo, text(n, "customerCode"), text(n, "warehouseCode"),
                text(n, "channelCode"),
                text(addr, "name"), text(addr, "country"), text(addr, "state"),
                text(addr, "city"), text(addr, "address"), text(addr, "zipCode"),
                decimal(n, "declaredAmount"), text(n, "currency"), lines);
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
     *  中文 Excel/输入法复制填充常见。对照层单号/币种两侧同用此口径。 */
    static String stripUnicodeWhitespace(String s) {
        if (s == null) {
            return null;
        }
        int start = 0, end = s.length();
        while (start < end && isUnicodeWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isUnicodeWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean isUnicodeWhitespace(char c) {
        return Character.isWhitespace(c)
                || c == '\u00A0' || c == '\u2007' || c == '\u202F' || c == '\uFEFF';
    }

    private static BigDecimal decimal(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isNumber() ? v.decimalValue() : null;
    }
}
