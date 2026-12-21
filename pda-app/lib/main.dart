import 'dart:async';
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'src/api_client.dart';
import 'src/camera_scan_page.dart';
import 'src/device_store.dart';
import 'src/native_store.dart';
import 'src/job_flow.dart';
import 'src/models.dart';
import 'src/offline_queue.dart';
import 'src/scan_channel.dart';

/// 飞思博 PDA 扫描端（一期）。
/// 设计：开发文档/PDA联动设计-20261220.md；契约：contracts/wms.openapi.yaml v1.0.27。
/// 扫描端无业务规则：能不能收、收多少全由后端判定回三态，端上只呈现+声震色反馈。
void main() => runApp(const FleexPdaApp());

const appVersion = '0.2.0';

String newClientActionId() {
  final r = Random.secure();
  final bytes = List<int>.generate(16, (_) => r.nextInt(256));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  String hex(int start, int end) => bytes
      .sublist(start, end)
      .map((b) => b.toRadixString(16).padLeft(2, '0'))
      .join();
  return '${hex(0, 4)}-${hex(4, 6)}-${hex(6, 8)}-${hex(8, 10)}-${hex(10, 16)}';
}

class FleexPdaApp extends StatelessWidget {
  const FleexPdaApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: '飞思博 PDA',
      theme: ThemeData(
        colorSchemeSeed: const Color(0xFF1D49A7),
        useMaterial3: true,
      ),
      home: const LoginPage(),
    );
  }
}

/// 应用级状态：API 客户端 + 双通道 + 离线队列（文件存储，杀进程不丢）
/// + 设备绑定（安全存储恢复/落盘）。
class AppState {
  AppState({
    required this.api,
    required this.manual,
    required this.channel,
    required this.queue,
    required this.bindings,
    required this.server,
    required this.tenantId,
    this.binding,
  });

  final PdaApiClient api;
  final ManualScanChannel manual;
  final MergedScanChannel channel;
  final OfflineQueue queue;
  final BindingRepository bindings;
  final String server;
  final String tenantId;
  DeviceBinding? binding;

  bool get isBound => binding != null && api.isBound;

  static Future<AppState> create({
    required String baseUrl,
    required String tenantId,
    SecureStore? store,
  }) async {
    final secure = store ?? NativeSecureStore();
    final manual = ManualScanChannel();
    final api = PdaApiClient(baseUrl: baseUrl, tenantId: tenantId);
    final repo = BindingRepository(secure);
    final state = AppState(
      api: api,
      manual: manual,
      channel: MergedScanChannel([BroadcastScanChannel(), manual]),
      queue: OfflineQueue(FileQueueStore(await secure.appDir())),
      bindings: repo,
      server: baseUrl,
      tenantId: tenantId,
    );
    // 恢复绑定：仅当服务器/租户与注册时一致才注入凭证，换环境明示重绑不串用。
    final saved = await repo.load();
    if (saved != null &&
        saved.server == baseUrl &&
        saved.tenantId == tenantId) {
      state.binding = saved;
      api.restoreBinding(
        deviceId: saved.deviceId,
        warehouseId: saved.warehouseId,
        credential: saved.credential,
      );
    }
    return state;
  }

  /// 注册成功后落安全存储（凭证仅此一次明文，立即加密落盘）。
  Future<void> persistBinding({
    required String serial,
    required String vendor,
    required String model,
  }) async {
    final b = DeviceBinding(
      deviceId: api.deviceId!,
      warehouseId: api.warehouseId!,
      credential: api.deviceCredential!,
      serial: serial,
      vendor: vendor,
      model: model,
      server: server,
      tenantId: tenantId,
    );
    await bindings.save(b);
    binding = b;
  }

  Future<void> unbind() async {
    await bindings.clear();
    binding = null;
    api.clearBinding();
  }
}

class LoginPage extends StatefulWidget {
  const LoginPage({super.key});

  @override
  State<LoginPage> createState() => _LoginPageState();
}

class _LoginPageState extends State<LoginPage> {
  final _server = TextEditingController(text: 'http://10.0.2.2:8080');
  final _tenant = TextEditingController(text: 'FLEEXDEV');
  final _account = TextEditingController();
  final _password = TextEditingController();
  bool _busy = false;
  String? _error;

  Future<void> _login() async {
    setState(() {
      _busy = true;
      _error = null;
    });
    try {
      final state = await AppState.create(
        baseUrl: _server.text.trim(),
        tenantId: _tenant.text.trim(),
      );
      await state.api.login(_account.text.trim(), _password.text);
      if (!mounted) return;
      Navigator.of(context).pushReplacement(
        MaterialPageRoute(builder: (_) => HomePage(state: state)),
      );
    } catch (e) {
      if (mounted) setState(() => _error = '$e');
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('飞思博 PDA · WMS 登录')),
      body: ListView(
        padding: const EdgeInsets.all(24),
        children: [
          TextField(
            controller: _server,
            decoration: const InputDecoration(labelText: '服务器地址'),
          ),
          TextField(
            controller: _tenant,
            decoration: const InputDecoration(labelText: '租户'),
          ),
          TextField(
            controller: _account,
            decoration: const InputDecoration(labelText: 'WMS 员工账号'),
          ),
          TextField(
            controller: _password,
            obscureText: true,
            decoration: const InputDecoration(labelText: '密码'),
          ),
          if (_error != null)
            Padding(
              padding: const EdgeInsets.only(top: 16),
              child: Text(
                _error!,
                style: const TextStyle(color: Colors.red, fontSize: 16),
              ),
            ),
          const SizedBox(height: 24),
          FilledButton(
            onPressed: _busy ? null : _login,
            style: FilledButton.styleFrom(
              minimumSize: const Size.fromHeight(56),
            ),
            child: Text(
              _busy ? '登录中…' : '登录',
              style: const TextStyle(fontSize: 20),
            ),
          ),
        ],
      ),
    );
  }
}

/// 设备注册页：扫 OMP 绑定二维码（摄像头/扳机广播/手工粘贴）→ 解析一次性令牌
/// → 设备信息预填（厂商/型号/序列号可改）→ 注册 → 凭证落安全存储。
class RegisterPage extends StatefulWidget {
  const RegisterPage({super.key, required this.state});
  final AppState state;

  @override
  State<RegisterPage> createState() => _RegisterPageState();
}

class _RegisterPageState extends State<RegisterPage> {
  StreamSubscription<ScanEvent>? _sub;
  final _tokenInput = TextEditingController();
  final _serial = TextEditingController();
  final _model = TextEditingController();
  String _vendor = 'PHONE';
  String? _bindToken;
  String _status = '请扫 OMP 后台「PDA 设备管理」签发的绑定二维码（24 小时一次性）';
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    _sub = widget.state.channel.events.listen((e) => _onScanned(e.barcode));
    loadDeviceInfo().then((info) {
      if (!mounted) return;
      setState(() {
        if (_serial.text.isEmpty) _serial.text = info.serial;
        if (_model.text.isEmpty) _model.text = info.model;
        _vendor = info.vendor;
      });
    });
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }

  void _onScanned(String raw) {
    final token = parseBindToken(raw);
    setState(() {
      _bindToken = token;
      _status = token == null
          ? '扫到的不是绑定二维码，请扫 OMP 签发的绑定码'
          : '绑定令牌已识别，核对设备信息后点注册';
    });
    if (token != null) HapticFeedback.lightImpact();
  }

  Future<void> _camera() async {
    final event = await Navigator.of(context).push<ScanEvent>(
      MaterialPageRoute(builder: (_) => const CameraScanPage()),
    );
    if (event != null) _onScanned(event.barcode);
  }

  Future<void> _register() async {
    final token = _bindToken ?? parseBindToken(_tokenInput.text);
    if (token == null) {
      setState(() => _status = '未识别绑定令牌：扫二维码或粘贴令牌明文');
      return;
    }
    if (_serial.text.trim().isEmpty) {
      setState(() => _status = '设备序列号为空，请手工补填');
      return;
    }
    setState(() {
      _busy = true;
      _status = '注册中…';
    });
    try {
      await widget.state.api.registerDevice(
        bindToken: token,
        deviceSerial: _serial.text.trim(),
        vendor: _vendor,
        model: _model.text.trim().isEmpty ? 'unknown' : _model.text.trim(),
        appVersion: appVersion,
      );
      await widget.state.persistBinding(
        serial: _serial.text.trim(),
        vendor: _vendor,
        model: _model.text.trim(),
      );
      if (!mounted) return;
      HapticFeedback.lightImpact();
      Navigator.of(context).pop(true);
    } catch (e) {
      if (mounted) {
        HapticFeedback.heavyImpact();
        setState(() => _status = '注册失败：$e');
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('设备注册 · 绑定仓库')),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          Card(
            color: (_bindToken == null ? Colors.orange : Colors.green)
                .withValues(alpha: 0.15),
            child: Padding(
              padding: const EdgeInsets.all(20),
              child: Text(_status, style: const TextStyle(fontSize: 18)),
            ),
          ),
          const SizedBox(height: 16),
          FilledButton.tonal(
            style: FilledButton.styleFrom(
              minimumSize: const Size.fromHeight(56),
            ),
            onPressed: _camera,
            child: const Text('摄像头扫绑定二维码', style: TextStyle(fontSize: 20)),
          ),
          const SizedBox(height: 12),
          Row(
            children: [
              Expanded(
                child: TextField(
                  controller: _tokenInput,
                  decoration: const InputDecoration(labelText: '或粘贴绑定令牌明文（兜底）'),
                ),
              ),
              FilledButton(
                onPressed: () => _onScanned(_tokenInput.text),
                child: const Text('识别'),
              ),
            ],
          ),
          const SizedBox(height: 16),
          DropdownButtonFormField<String>(
            initialValue: _vendor,
            decoration: const InputDecoration(labelText: '厂商'),
            items: [
              for (final v in DeviceInfo.vendors)
                DropdownMenuItem(value: v, child: Text(v)),
            ],
            onChanged: (v) => setState(() => _vendor = v ?? 'OTHER'),
          ),
          TextField(
            controller: _model,
            decoration: const InputDecoration(labelText: '型号'),
          ),
          TextField(
            controller: _serial,
            decoration: const InputDecoration(labelText: '设备序列号'),
          ),
          const SizedBox(height: 24),
          FilledButton(
            style: FilledButton.styleFrom(
              minimumSize: const Size.fromHeight(64),
            ),
            onPressed: _busy ? null : _register,
            child: Text(
              _busy ? '注册中…' : '注册并绑定',
              style: const TextStyle(fontSize: 22),
            ),
          ),
        ],
      ),
    );
  }
}

class HomePage extends StatefulWidget {
  const HomePage({super.key, required this.state});
  final AppState state;

  @override
  State<HomePage> createState() => _HomePageState();
}

class _HomePageState extends State<HomePage> {
  int _pending = 0;
  String? _notice;

  Future<void> _refreshPending() async {
    final n = await widget.state.queue.pendingCount;
    if (mounted) setState(() => _pending = n);
  }

  Future<void> _heartbeat() async {
    if (!widget.state.isBound) return;
    try {
      final force = await widget.state.api.heartbeat(
        appVersion: appVersion,
        pendingSyncCount: await widget.state.queue.pendingCount,
      );
      if (force && mounted) {
        setState(() => _notice = '后端要求强制升级扫描端，请联系管理员更新后再作业');
      }
    } catch (e) {
      // 心跳失败明示但不阻断作业（设备停用会在动作提交时 403 明示）。
      if (mounted) setState(() => _notice = '设备心跳失败：$e');
    }
  }

  @override
  void initState() {
    super.initState();
    _refreshPending();
    _heartbeat();
  }

  Future<void> _sync() async {
    try {
      final outcome = await widget.state.queue.flush(
        widget.state.api.syncBatch,
      );
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text(
            '补传完成：成功 ${outcome.accepted} / 拒绝 ${outcome.rejected} / 待确认 ${outcome.needsConfirm}',
          ),
        ),
      );
    } catch (e) {
      if (mounted)
        ScaffoldMessenger.of(context)
            .showSnackBar(SnackBar(content: Text('补传失败：$e')));
    }
    _refreshPending();
  }

  Future<void> _register() async {
    final done = await Navigator.of(context).push<bool>(
      MaterialPageRoute(builder: (_) => RegisterPage(state: widget.state)),
    );
    if (done == true && mounted) {
      setState(() => _notice = null);
      _heartbeat();
    }
  }

  @override
  Widget build(BuildContext context) {
    final account = widget.state.api.session?.account ?? '';
    final binding = widget.state.binding;
    return Scaffold(
      appBar: AppBar(title: Text('作业 · $account')),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          if (!widget.state.isBound)
            Card(
              color: Colors.red.shade100,
              child: ListTile(
                title: const Text(
                  '设备未绑定仓库，扫码作业不可用',
                  style: TextStyle(fontSize: 18),
                ),
                subtitle: const Text('请扫 OMP 后台签发的绑定二维码注册本机'),
                trailing: FilledButton(
                  onPressed: _register,
                  child: const Text('去注册'),
                ),
              ),
            )
          else
            Card(
              color: Colors.green.shade100,
              child: ListTile(
                title: Text(
                  '已绑定仓库 #${binding!.warehouseId} · 设备 #${binding.deviceId}',
                  style: const TextStyle(fontSize: 16),
                ),
                subtitle: Text('${binding.vendor} ${binding.model}'),
                trailing: TextButton(
                  onPressed: () async {
                    await widget.state.unbind();
                    if (mounted) setState(() {});
                  },
                  child: const Text('解绑'),
                ),
              ),
            ),
          if (_notice != null)
            Card(
              color: Colors.amber.shade100,
              child: ListTile(title: Text(_notice!)),
            ),
          if (_pending > 0)
            Card(
              color: Colors.amber.shade100,
              child: ListTile(
                title: Text(
                  '待同步 $_pending 条',
                  style: const TextStyle(fontSize: 18),
                ),
                trailing: FilledButton(
                  onPressed: _sync,
                  child: const Text('立即补传'),
                ),
              ),
            ),
          const SizedBox(height: 8),
          for (final job in JobType.values)
            Padding(
              padding: const EdgeInsets.only(bottom: 12),
              child: FilledButton.tonal(
                style: FilledButton.styleFrom(
                  minimumSize: const Size.fromHeight(72),
                ),
                onPressed: widget.state.isBound
                    ? () async {
                        await Navigator.of(context).push(
                          MaterialPageRoute(
                            builder: (_) =>
                                JobPage(state: widget.state, job: job),
                          ),
                        );
                        _refreshPending();
                      }
                    : null,
                child: Text(job.label, style: const TextStyle(fontSize: 24)),
              ),
            ),
        ],
      ),
    );
  }
}

/// 作业页：扫码（扳机广播/摄像头/手工）→ resolve 解析呈现 → 数量/库位二次扫
/// （JobFlow 状态机）→ 提交动作 → 三态回执声震色。
/// 断网时可离线作业进文件队列明示待同步；复核必须在线（设计 §6）。
class JobPage extends StatefulWidget {
  const JobPage({super.key, required this.state, required this.job});
  final AppState state;
  final JobType job;

  @override
  State<JobPage> createState() => _JobPageState();
}

class _JobPageState extends State<JobPage> {
  StreamSubscription<ScanEvent>? _sub;
  final _manualInput = TextEditingController();
  final _qtyInput = TextEditingController(text: '1');
  late final JobFlow _flow = JobFlow(widget.job);
  String _status = '等待扫码（PDA 扳机 / 摄像头 / 手工录入）';
  Color _statusColor = Colors.blueGrey;
  ResolveResult? _resolved;
  ScanEvent? _lastScan;
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    _sub = widget.state.channel.events.listen(_onScan);
  }

  @override
  void dispose() {
    _sub?.cancel();
    super.dispose();
  }

  void _feedback(ReceiptResult result, String message) {
    switch (result) {
      case ReceiptResult.accepted:
        HapticFeedback.lightImpact();
        _statusColor = Colors.green;
      case ReceiptResult.rejected:
        HapticFeedback.heavyImpact();
        _statusColor = Colors.red;
      case ReceiptResult.needsConfirm:
        HapticFeedback.mediumImpact();
        _statusColor = Colors.orange;
    }
    setState(() => _status = message);
  }

  Future<void> _onScan(ScanEvent event) async {
    if (_busy) return;
    setState(() {
      _lastScan = event;
      _status = '已扫 ${event.barcode}（${event.source}），解析中…';
      _statusColor = Colors.blueGrey;
    });
    final warehouseId = widget.state.api.warehouseId;
    if (warehouseId == null) {
      _feedback(ReceiptResult.needsConfirm, '设备未绑定仓库：请先回首页扫绑定二维码注册');
      return;
    }
    ResolveResult? resolved;
    try {
      resolved = await widget.state.api.resolve(
        warehouseId: warehouseId,
        barcode: event.barcode,
        symbology: event.symbology,
        context: widget.job.context,
      );
    } catch (e) {
      // 解析失败（断网）：可离线作业仍推进状态机入队，复核明示阻断。
      if (!widget.job.offlineQueueable) {
        if (mounted) _feedback(ReceiptResult.rejected, '复核必须在线解析，断网阻断：$e');
        return;
      }
    }
    if (!mounted) return;
    final hint = _flow.onScan(
      event.barcode,
      resolvedCodeType: resolved?.codeType,
    );
    setState(() {
      _resolved = resolved;
      _status =
          hint ??
          (resolved == null
              ? '离线已扫 ${event.barcode}，提交将进队列补传'
              : resolved.found
              ? (resolved.summary ?? resolved.codeType)
              : (resolved.hint ?? '未匹配：${event.barcode}'));
      _statusColor = _flow.canSubmit ? Colors.blue : Colors.orange;
    });
  }

  Future<void> _submit() async {
    _flow.setQty(int.tryParse(_qtyInput.text.trim()) ?? 0);
    final action = _flow.buildAction(
      clientActionId: newClientActionId(),
      refId: _resolved?.refId,
      scannedAt: _lastScan?.scannedAt,
    );
    if (action == null || _busy) {
      if (_flow.needsLocation && _flow.locationBarcode == null) {
        _feedback(ReceiptResult.needsConfirm, '上架须先扫目标库位码再提交');
      } else if (_flow.needsQty && _flow.qty <= 0) {
        _feedback(ReceiptResult.needsConfirm, '数量须大于 0');
      }
      return;
    }
    setState(() => _busy = true);
    try {
      final receipt = await widget.state.api.submitAction(action);
      if (mounted) {
        _feedback(receipt.result, receipt.message ?? receipt.result.wire);
        if (receipt.result == ReceiptResult.accepted) {
          _flow.reset();
          _qtyInput.text = '1';
          _resolved = null;
          _lastScan = null;
        }
      }
    } catch (e) {
      if (!mounted) return;
      if (widget.job.offlineQueueable) {
        await widget.state.queue.enqueue(action);
        if (mounted) {
          _feedback(ReceiptResult.needsConfirm, '网络异常已进离线队列，待同步补传（$e）');
          _flow.reset();
          _qtyInput.text = '1';
        }
      } else {
        _feedback(ReceiptResult.rejected, '复核必须在线拿到回执，断网阻断：$e');
      }
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  Future<void> _camera() async {
    final event = await Navigator.of(context).push<ScanEvent>(
      MaterialPageRoute(builder: (_) => const CameraScanPage()),
    );
    if (event != null) _onScan(event);
  }

  @override
  Widget build(BuildContext context) {
    final flow = _flow;
    return Scaffold(
      appBar: AppBar(title: Text(widget.job.label)),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          Card(
            color: _statusColor.withValues(alpha: 0.15),
            child: Padding(
              padding: const EdgeInsets.all(20),
              child: Text(
                _status,
                style: TextStyle(fontSize: 20, color: _statusColor),
              ),
            ),
          ),
          if (flow.primaryBarcode != null)
            ListTile(
              title: Text('主码：${flow.primaryBarcode}'),
              subtitle: Text(
                flow.needsLocation
                    ? '库位：${flow.locationBarcode ?? '待扫库位码'}'
                    : widget.job == JobType.review
                    ? '复核已扫 ${flow.reviewCount} 件'
                    : '',
              ),
            ),
          if (flow.needsQty)
            Row(
              children: [
                IconButton(
                  iconSize: 36,
                  onPressed: () {
                    final v = (int.tryParse(_qtyInput.text) ?? 1) - 1;
                    _qtyInput.text = '${v < 1 ? 1 : v}';
                    setState(() {});
                  },
                  icon: const Icon(Icons.remove_circle_outline),
                ),
                Expanded(
                  child: TextField(
                    controller: _qtyInput,
                    keyboardType: TextInputType.number,
                    textAlign: TextAlign.center,
                    style: const TextStyle(fontSize: 24),
                    decoration: const InputDecoration(labelText: '数量'),
                    onChanged: (_) => setState(() {}),
                  ),
                ),
                IconButton(
                  iconSize: 36,
                  onPressed: () {
                    _qtyInput.text =
                        '${(int.tryParse(_qtyInput.text) ?? 0) + 1}';
                    setState(() {});
                  },
                  icon: const Icon(Icons.add_circle_outline),
                ),
              ],
            ),
          const SizedBox(height: 16),
          Row(
            children: [
              Expanded(
                child: TextField(
                  controller: _manualInput,
                  decoration: InputDecoration(
                    labelText: flow.phase == JobPhase.awaitingLocation
                        ? '手工录入位码（兜底）'
                        : '手工录入条码（兜底）',
                  ),
                ),
              ),
              FilledButton(
                onPressed: () {
                  widget.state.manual.inject(_manualInput.text);
                  _manualInput.clear();
                },
                child: const Text('注入'),
              ),
            ],
          ),
          const SizedBox(height: 16),
          FilledButton.tonal(
            style: FilledButton.styleFrom(
              minimumSize: const Size.fromHeight(56),
            ),
            onPressed: _camera,
            child: Text(
              flow.phase == JobPhase.awaitingLocation ? '摄像头扫库位码' : '摄像头扫码',
              style: const TextStyle(fontSize: 20),
            ),
          ),
          const SizedBox(height: 12),
          FilledButton(
            style: FilledButton.styleFrom(
              minimumSize: const Size.fromHeight(64),
            ),
            onPressed: _busy ? null : _submit,
            child: Text(
              '提交${widget.job.label}',
              style: const TextStyle(fontSize: 22),
            ),
          ),
        ],
      ),
    );
  }
}
