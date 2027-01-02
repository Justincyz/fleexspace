// 文件说明：领星费用与本系统计费逐单对照服务——差异/币种不一致/
// 字段缺失一律判 mismatched 并落异常队列（异常必有落点）。
// 来源：深挖六十五至八十四轮，QA155–QA173 黑盒缺陷逐轮修复。
package com.fleexspace.integration.adapters.lingxing;

import com.fleexspace.integration.adapters.lingxing.LingxingOmsClient.LingxingFee;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 领星费用同单对照骨架（深挖六十五轮）：领星费用按出库单号聚合
 * （同单多费用行求和、币种须一致）后与本系统同单计费结果对照。
 * 差异超容差、本地无对应计费、币种不符一律经 exceptionSink
 * 落异常队列（调用方绑连接/责任人），绝不静默放过——
 * 守「异常必有落点」。本地计费查口由装配层注入（费用单据聚合），
 * 本骨架不直连计费表；真实费用字段/路径待实操账号核实登记。
 *
 * 深挖六十六轮（D-155-02）：同单费用行币种不一致直接判
 * mismatched 并落一条异常，不跨币种求和与本地总额比较
 * （旧口径误求和可误判 matched）。
 *
 * 深挖六十七轮（D-156-01）：费用行币种缺失（null/空白）同样
 * 直接判 mismatched 并落一条异常，绝不静默当同币种求和
 * 判 matched（拉取层 fetchFeePageResult 亦明示拒绝此类行）。
 *
 * 深挖六十八轮（D-157-01）：本地计费币种缺失（null/空白）同样
 * 直接判 mismatched 并落一条异常，绝不静默当同币种判 matched；
 * 币种两侧统一 trim+大写归一后比较（大小写/空白差异不误判）。
 *
 * 深挖六十九轮（D-158-01）：本地计费总额缺失（null）同样直接判
 * mismatched 并落一条异常，绝不抛 NPE 中断整批。对照层其余
 * null 输入面同口径：费用列表 null 明示落异常；空费用行、
 * 单号缺失行、金额缺失行（含同单部分行缺失不部分求和）各判
 * mismatched 落异常；本地查口缺失/返回 null/抛错按该单
 * mismatched 落异常；异常落点缺失不崩、落点抛错隔离计数
 * （sinkFailures，调用方据此告警补落，同 D-155-01 口径）。
 * 任一单异常绝不中断其余单对照。
 *
 * 深挖七十轮（D-159-01）：出库单号 trim 归一后再聚合/查口
 * （与币种同口径），同单带空格与不带空格行不拆单误报；
 * 拉取层 text() 同口径 trim。
 *
 * 深挖七十一轮（D-160-01）：Unicode 空白（全角空格 U+3000、
 * 不换行空格 U+00A0 等）与普通空格同口径归一——单号/币种
 * 两侧、拉取层 text() 一致（stripUnicodeWhitespace），
 * 纯 Unicode 空白视同缺失，同单不拆单误报。
 *
 * 深挖七十二轮（D-161-01）：零宽字符族（U+200B/U+200C/
 * U+200D/U+2060，网页/聊天复制粘贴常见）同口径归一，
 * 纯零宽字符视同缺失。
 *
 * 深挖七十三轮（D-162-01）：Unicode Cf 格式字符族（软连字符/
 * 方向标记/嵌入/隔离等）及组合连接符/变体选择符同口径归一，
 * 身份字段内部亦去除，纯格式字符视同缺失；自由文本内部
 * 连接符合法语义保留（拉取层 text() 仅去边缘填充）。
 *
 * 深挖七十四轮（D-163-01）：归一判定改按 code point，增补平面
 * Cf/Mn（语言标签/标签空格/增补变体选择符）不漏检；扩 Cc
 * 控制字符与空白冒充字符族（Hangul 填充/盲文空白/对象替换符）
 * 同口径归一，两侧与拉取层一致，纯填充字符视同缺失。
 *
 * 深挖七十五轮（D-164-01）：扩 Cn 未分配、Co 私用（图标字体）、
 * 替换符 U+FFFD（编码损坏残留）与 Me/Mc 组合记号族同口径归一；
 * Me/Mc 身份字段内部去除、自由文本内部保留，两侧与拉取层一致。
 *
 * 深挖七十六轮（D-165-01）：身份字段/币种两侧 NFKC 兼容归一
 * （全角单号/币种、半角片假名、带圈/上标/罗马数字/连字等
 * 归一为标准写法，中文输入法全角误输不拆单误报），拉取层
 * 身份字段同口径；自由文本保留原样，不做 NFKC。
 *
 * 深挖七十七轮（D-166-01）：身份字段/币种两侧同形字映射归一
 * （西里尔/希腊同形字母回拉丁字母、阿拉伯-印度等 Nd 十进制
 * 数字回 ASCII 数字，复制粘贴/误切键盘布局不拆单误报），
 * 拉取层身份字段同口径；自由文本保留原样，不做映射。
 *
 * 深挖七十八轮（D-167-01）：补亚美尼亚/科普特同形字与连字符族
 * 归一，希腊月形 Sigma Ϲ/ϲ 在 NFKC 前映射 C/c（真 Σ/ς 保留），
 * 两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖七十九轮（D-168-01）：补科普特其余同形字、亚美尼亚 Ս/Տ/ո、
 * 切罗基 Ꭺ/Ꭰ/Ꮋ/Ꮐ 同形字与分隔符族（斜杠/中点/长破折号归一
 * '-'）归一，两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖八十轮（D-169-01）：补切罗基 Ꮟ/Ꮎ/Ꮪ/Ꮯ、傈僳 ꓠ、加拿大
 * 原住民 ᐯ 同形字与圆点分隔符族（•/∙/⋅/՝/⸱/╲/∖ 归一 '-'）
 * 归一，两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖八十一轮（D-170-01）：补切罗基小写同形字（ꮟꮎꮪꮯꭰꮋꮐꭹ
 * 与大写同口径）与点分隔符族（․/‥/…/﹒ NFKC 前归一单个
 * '-'，真句点保留）归一，两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖八十二轮（D-171-01）：补分隔符变体族（﹍/﹏/＿、∶/꞉、；、
 * ｜/¦、～/∼ 归一 '-'，NFKC 分解变体形在 NFKC 前映射，真下划线
 * 等真形保留）与同形字 Ᏼ/Ꭵ/ꓭ/ᐠ 归一，两侧与拉取层同口径；
 * 自由文本保留原样。
 *
 * 深挖八十三轮（D-172-01）：补斜线/反斜线/冒号分隔符变体族
 * （／/⧸、＼/⧵、：/﹕ 归一 '-'，NFKC 分解变体形在 NFKC 前
 * 映射，真斜线/反斜线/冒号保留）与同形字 ꓬ/ᐟ/ᗷ/ꓮ 归一，
 * 两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖八十四轮（D-173-01）：补弯引号/撇号分隔符族
 * （‘’“”ʼ 等归一 '-'，双 prime ″/‶ 在 NFKC 前映射，
 * 真引号 '/" 保留），两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖八十五轮（D-174-01）：补重音/声调修饰符与装饰引号
 * 分隔符族（ˈˊˋ˝ˉ˴、❟❠ 归一 '-'，三重/四重 prime
 * ‴/⁗ 在 NFKC 前映射单个 '-'，真引号 '/" 保留），两侧与
 * 拉取层同口径；自由文本保留原样。
 *
 * 深挖八十六轮（D-175-01）：补其余修饰字母/声调符号分隔符族
 * （˺˾˿ˀˁ˂˃˄˅ˆˇˌˍˎˏːˑ˒˓˔˕˖˗ 归一 '-'，间距克隆符
 * ˘˙˚˛˜ 在 NFKC 前映射单个 '-' 不生成空格，真引号 '/"
 * 保留），两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖八十七轮（D-176-01）：补其余修饰字母分隔符族
 * （ʰʱʲʳʴʵʶʷʸ˞˟ˠˡˢˣˤ˥˦˧˨˩˪˫ˬ˭ˮ˯˰˱˲˳˵˶˷˸˹˺˻˼˽˾˿
 * 归一 '-'，上标字母族在 NFKC 前映射单个 '-' 不生成字母形，
 * 真引号 '/" 保留），两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖八十八轮（D-177-01）：补组合附加符号分隔符族
 * （U+0300–036F 归一 '-'，在 NFKC 组合/移除前映射，不与
 * 真单互撞、不组合拆单；U+034F 组合连接符维持不可见移除；
 * IPA 喉塞类 ʔʕʠʡʢ、᛫ 卢恩单点归一 '-'，‗ 双低线在
 * NFKC 前映射单个 '-' 不生成空格，真引号 '/" 保留），
 * 两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖八十九轮（D-178-01）：补组合附加符号扩展块分隔符族
 * （补充块 U+1AB0–1AFF、扩展块 U+1DC0–1DFF、半组合符
 * U+FE20–FE2F、符号组合符 U+20D0–20FF、西里尔组合符
 * U+0483–0489 全段含块内未分配保留码点、卢恩标点 ᛬᛭、
 * 修饰声调字母 ꜀–ꜟ 归一 '-'，在 NFKC/移除前映射，不与
 * 真单互撞；块外孤立未分配码点维持移除，真引号 '/"
 * 保留），两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖九十轮（D-179-01）：补各文字系统组合记号分隔符族
 * （希伯来/阿拉伯/泰文/乐谱/高棉/科普特/天城文扩展/
 * 古彼尔姆/U+FB1E 全段归一 '-'，在 NFKC/移除前映射，
 * 不与真单互撞；并立通则：其余 Mn/Me/Mc 组合记号作
 * 身份字段内部字符一律归一 '-'，边缘维持填充去除；
 * 不可见格式符（变体选择符/标签符/词连接符/组合连接符）
 * 维持移除，真引号 '/" 保留），两侧与拉取层同口径；
 * 自由文本保留原样。
 *
 * 深挖九十一轮（D-180-01）：枚举段组合记号边缘口径与通则
 * 统一——单号/币种首尾组合记号按填充去除（不生成 -OBS-1 /
 * -USD），内部仍归一 '-'，纯记号视同缺失；行/段分隔符
 * U+2028/U+2029 与 Ogham 空格 U+1680 内部归一普通空格
 * （与其余空白族同口径），两侧与拉取层同口径；自由文本
 * 保留原样。
 *
 * 深挖九十二轮（D-181-01）：组合记号与既有分隔符相邻或双
 * 记号连写多生成一个 '-' 拆单——内部记号串贴分隔符（真
 * 分隔符/变体形/可见分隔符/空白）整串吸收、分隔符保留，
 * 不贴分隔符的记号串只生成单个 '-'，真双分隔符保留不
 * 折叠；两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖九十三轮（D-182-01）：半角中点 U+FF65/希腊 ano
 * teleia U+0387 经 NFKC 分解后才命中分隔符口径、记号贴
 * 其前后吸收判定漏判多生成 '-'，吸收判定一并覆盖
 * （含小连字符 U+FE63）；逗号族裁定纳入吸收口径、真
 * 逗号/顿号/句号本身保留原样；两侧与拉取层同口径；
 * 自由文本保留原样。
 *
 * 深挖九十四轮（D-183-01）：小分号 U+FE54/全角引号
 * U+FF02/小反斜线 U+FE68 记号贴其前后吸收判定漏判
 * 多生成 '-'，吸收判定一并覆盖（原表 U+FF22 全角
 * 字母 B 系笔误一并更正）；标点族（# $ % & * + 等
 * 真形与全角/小形）裁定纳入吸收口径、本身保留原样；
 * 两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖九十五轮（D-184-01）：符号族（©®°±×÷§¶†‡‰
 * €£¥¢、全角货币符 U+FFE0/FFE1/FFE5、★✓→、倒问号
 * U+00BF/倒叹号 U+00A1）记号贴其前后吸收判定漏判
 * 多生成 '-'，裁定纳入吸收口径、本身保留真形（全角
 * 货币符 NFKC 归一 ¢£¥）；两侧与拉取层同口径；自由
 * 文本保留原样。
 *
 * 深挖九十六轮（D-185-01）：其余符号族（¤¬、货币符
 * ₹₽₩₿₺、数学符 ∑√∞≈≠≤≥、装饰符 ☆✔✗♥♠♣♦♪、箭头
 * ←↑↓↔⇒、‱‸※℮ 与全角 ￢￦）记号贴其前后吸收判定
 * 漏判多生成 '-'，裁定纳入吸收口径、本身保留真形
 * （全角 NFKC 归一 ¬₩）；全角断线 ￤/间距克隆符
 * ¨¯´¸￣ 同口径归一单个 '-'、记号吸收不生成双连字符/
 * 空格形；ªºµ²³¹ 与 ™№ 等分解为字母数字者为内容字符
 * 不纳入；两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖九十七轮（D-186-01）：其余符号族（货币符 ₱₴₸₼₾、
 * 数学符 ∀∃∅∈ 等、箭头/装饰/几何/杂项/技术符、〰〽㊗㊙）
 * 记号贴其前后吸收判定漏判多生成 '-'，裁定按 Unicode
 * 通用类别 S 类通则（Sm/Sc/Sk/So）纳入吸收口径、本身
 * 保留真形，〰〽 非 S 类显式补入；NFKC 分解含 ASCII
 * 字母数字者（™№Ⓐ℃㎡ 等）为内容字符不纳入，不可见
 * 符号 U+FFFD 维持移除不吸收；两侧与拉取层同口径；
 * 自由文本保留原样。
 *
 * 深挖九十八轮（D-187-01）：CJK 括号 〈〉《》【】〔〕
 * 〖〗〘〙〚〛、Po ⁎⁑⁂⁓、Pc ⁀⁔‿ 记号贴其前后吸收
 * 判定漏判多生成 '-'，裁定按 Unicode 通用类别 P 类
 * 通则（Pc/Pd/Ps/Pe/Pi/Pf/Po）纳入吸收口径、本身保留
 * 真形；NFKC 分解含 ASCII 字母数字者为内容字符不纳入，
 * 不可见符维持移除不吸收；两侧与拉取层同口径；
 * 自由文本保留原样。
 *
 * 深挖九十九轮（D-188-01）：不可见格式符（Cf/Cc/Co/Cn/
 * U+FFFD/U+115F/U+2800 等）夹在组合记号串与分隔符之间
 * 时吸收判定不透明多生成 '-'，裁定记号串相邻判定对全部
 * 不可见符透明——其本身维持移除口径、仅不打断吸收相邻
 * 性；内容字符仍不纳入吸收、真双分隔符保留不折叠；
 * 两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖一百轮（D-189-01）：斜线/反斜线/竖线变体族
 * （⧶⧷╱⧺⧻⧹ 与双竖线 ‖❘❙❚∣∥⎸⎹）单独作分隔符保留
 * 原样，与同族 ⧸⧵╲⁄∕¦ 已归一 '-' 口径不一致拆单，
 * 裁定变体族补映射归一 '-'；真斜线/反斜线/竖线保留
 * 原样、真双分隔符保留不折叠；两侧与拉取层同口径；
 * 自由文本保留原样。
 *
 * 深挖一百零一轮（D-190-01）：斜线/竖线同族残余变体
 * （⫽⫻∤∦⏐⎮ǀǁǂ╳）单独作分隔符保留原样，与同族
 * ⧶⧷╱⧺⧻⧹‖❘❙❚∣∥⎸⎹ 及 ⧸⧵╲⁄∕¦ 已归一 '-'
 * 口径不一致拆单，裁定残余变体族补映射归一 '-'；
 * 真斜线/反斜线/竖线保留原样、真双分隔符保留不折叠；
 * 两侧与拉取层同口径；自由文本保留原样。
 *
 * 深挖一百零二轮（D-191-01）：斜线/竖线同族残余变体
 * （ǃ⫼⫴⦀⫾⫿⎪⦙⦚⟋⟍）单独作分隔符保留原样，与同族
 * ⫽⫻∤∦⏐⎮ǀǁǂ╳ 及 ⧶⧷╱⧺⧻⧹‖❘❙❚∣∥⎸⎹、⧸⧵╲⁄∕¦
 * 已归一 '-' 口径不一致拆单，裁定残余变体族补映射
 * 归一 '-'；真斜线/反斜线/竖线保留原样、真双分隔符
 * 保留不折叠；两侧与拉取层同口径；自由文本保留原样。
 */
public class LingxingFeeReconciliationService {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(LingxingFeeReconciliationService.class);

    /** 本系统同单计费结果（聚合总额 + 币种）。 */
    public record LocalFee(BigDecimal totalAmount, String currency) {}

    public record ReconcileResult(int ordersCompared, int matched, int mismatched,
                                  int sinkFailures) {}

    private final BigDecimal tolerance;

    public LingxingFeeReconciliationService(BigDecimal tolerance) {
        this.tolerance = tolerance == null ? BigDecimal.ZERO : tolerance.abs();
    }

    public ReconcileResult reconcile(List<LingxingFee> fees,
                                     Function<String, Optional<LocalFee>> localLookup,
                                     Consumer<String> exceptionSink) {
        AtomicInteger sinkFailures = new AtomicInteger();
        Consumer<String> sink = msg -> {
            if (exceptionSink == null) {
                return;
            }
            try {
                exceptionSink.accept(msg);
            } catch (RuntimeException e) {
                // D-155-01 同口径：落点自身失败隔离计数+日志，不中断整批。
                sinkFailures.incrementAndGet();
                log.error("领星费用对照异常落点失败，须告警补落: {}", msg, e);
            }
        };
        if (fees == null) {
            sink.accept("领星费用同单对照异常：费用列表缺失（null），无法对照，须人工核对");
            return new ReconcileResult(0, 0, 0, sinkFailures.get());
        }
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        Map<String, String> currencies = new LinkedHashMap<>();
        Set<String> mixedCurrency = new LinkedHashSet<>();
        Set<String> missingCurrency = new LinkedHashSet<>();
        Set<String> missingAmount = new LinkedHashSet<>();
        int orphanRows = 0;
        for (LingxingFee fee : fees) {
            // D-159-01/D-160-01：单号 Unicode 空白归一后聚合/查口，
            // 与币种同口径；纯 Unicode 空白视同单号缺失。
            String orderNo = fee == null ? null
                    : LingxingOmsClient.normalizeIdentity(fee.outboundOrderNo());
            if (orderNo == null || orderNo.isEmpty()) {
                orphanRows++;
                sink.accept("领星费用同单对照异常：费用行出库单号缺失，无法同单对照，须人工核对");
                continue;
            }
            if (fee.amount() == null) {
                // D-158-01 同口径：金额缺失行所在单整单 mismatched，
                // 不部分求和误判 matched；异常只落一条。
                if (missingAmount.add(orderNo)) {
                    sink.accept("领星费用同单对照异常：单 " + orderNo
                            + " 费用行金额缺失，不求和对照，须人工核对");
                }
                totals.putIfAbsent(orderNo, BigDecimal.ZERO);
                continue;
            }
            totals.merge(orderNo, fee.amount(), BigDecimal::add);
            String currency = normalizeCurrency(fee.currency());
            if (currency == null || currency.isEmpty()) {
                // D-156-01：币种缺失明示落异常，不静默当同币种。
                if (missingCurrency.add(orderNo)) {
                    sink.accept("领星费用同单对照异常：单 " + orderNo
                            + " 费用行币种缺失，不求和对照，须人工核对");
                }
                continue;
            }
            String prev = currencies.putIfAbsent(orderNo, currency);
            if (prev != null && !prev.equals(currency)
                    && mixedCurrency.add(orderNo)) {
                sink.accept("领星费用同单对照异常：单 " + orderNo
                        + " 费用行币种不一致（" + prev + "/" + currency
                        + "），不跨币种求和对照，须人工核对");
            }
        }
        int matched = 0, mismatched = orphanRows;
        for (Map.Entry<String, BigDecimal> e : totals.entrySet()) {
            String orderNo = e.getKey();
            if (mixedCurrency.contains(orderNo) || missingCurrency.contains(orderNo)
                    || missingAmount.contains(orderNo)) {
                // D-155-02/D-156-01/D-158-01：币种不一致/缺失、金额缺失
                // 直接 mismatched，异常已落，不求和比较。
                mismatched++;
                continue;
            }
            BigDecimal lingxingTotal = e.getValue();
            String currency = currencies.get(orderNo);
            Optional<LocalFee> local;
            try {
                local = localLookup == null ? null : localLookup.apply(orderNo);
            } catch (RuntimeException ex) {
                mismatched++;
                sink.accept("领星费用同单对照异常：单 " + orderNo
                        + " 本系统计费查口失败（" + ex.getClass().getSimpleName()
                        + "），无法对照，须人工核对");
                continue;
            }
            if (local == null || local.isEmpty()) {
                mismatched++;
                sink.accept("领星费用同单对照差异：单 " + orderNo + " 领星费用 "
                        + lingxingTotal + " " + currency + "，本系统无对应计费，须核查是否漏计费");
                continue;
            }
            LocalFee lf = local.get();
            if (lf.totalAmount() == null) {
                // D-158-01：本地总额缺失明示落异常，不抛 NPE 中断整批。
                mismatched++;
                sink.accept("领星费用同单对照异常：单 " + orderNo
                        + " 本系统计费总额缺失，不对照判 matched，须人工核对");
                continue;
            }
            String localCurrency = normalizeCurrency(lf.currency());
            if (localCurrency == null || localCurrency.isEmpty()) {
                // D-157-01：本地币种缺失明示落异常，不静默当同币种判 matched。
                mismatched++;
                sink.accept("领星费用同单对照异常：单 " + orderNo
                        + " 本系统计费币种缺失，不对照判 matched，须人工核对");
                continue;
            }
            if (currency != null && !currency.equals(localCurrency)) {
                mismatched++;
                sink.accept("领星费用同单对照差异：单 " + orderNo + " 币种不一致（领星 "
                        + currency + " / 本系统 " + localCurrency + "），须人工核对");
                continue;
            }
            BigDecimal diff = lingxingTotal.subtract(lf.totalAmount()).abs();
            if (diff.compareTo(tolerance) > 0) {
                mismatched++;
                sink.accept("领星费用同单对照差异：单 " + orderNo + " 领星费用 "
                        + lingxingTotal + " " + currency + "，本系统计费 " + lf.totalAmount()
                        + "，差异 " + diff + " 超容差 " + tolerance);
            } else {
                matched++;
            }
        }
        return new ReconcileResult(totals.size() + orphanRows, matched, mismatched,
                sinkFailures.get());
    }

    /** 币种归一（深挖六十八/七十一轮）：Unicode 空白归一+大写，
     *  两侧统一口径；null 保持 null。 */
    static String normalizeCurrency(String currency) {
        return currency == null ? null
                : LingxingOmsClient.normalizeIdentity(currency)
                        .toUpperCase(java.util.Locale.ROOT);
    }
}
