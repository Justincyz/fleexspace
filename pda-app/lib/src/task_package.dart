import 'dart:convert';
import 'dart:io';

import 'models.dart';

/// 任务包预下载（跨区域架构 §4：开工/联网时整包拉取，断网可完成整波次）。
///
/// 包内容一期 = tasks/next 待办任务快照 + 拉取时刻 + 仓库；
/// 库位/SKU 字典与面单模板预取待后端字典端点（登记未做，不臆造接口）。
/// 断网时端上呈现缓存任务并明示「缓存于 HH:mm，可能已过期」，
/// 完成类动作仍走离线队列/在线回执分级（设计 §6），缓存不产生新口径。
class TaskPackage {
  const TaskPackage({
    required this.warehouseId,
    required this.fetchedAt,
    required this.tasks,
  });

  final int warehouseId;
  final DateTime fetchedAt;
  final List<PdaTask> tasks;

  /// 缓存是否过期：超过 [maxAge] 视为陈旧，端上须明示且联网后先刷新再开工。
  bool isStale(DateTime now, {Duration maxAge = const Duration(hours: 4)}) =>
      now.difference(fetchedAt) > maxAge;

  Map<String, dynamic> toJson() => {
    'warehouseId': warehouseId,
    'fetchedAt': fetchedAt.toIso8601String(),
    'tasks': tasks.map((t) => t.toJson()).toList(),
  };

  factory TaskPackage.fromJson(Map<String, dynamic> j) => TaskPackage(
    warehouseId: (j['warehouseId'] as num).toInt(),
    fetchedAt: DateTime.parse(j['fetchedAt'] as String),
    tasks: ((j['tasks'] as List?) ?? const [])
        .map((e) => PdaTask.fromJson((e as Map).cast<String, dynamic>()))
        .toList(),
  );
}

/// 任务包文件缓存：原子写（tmp+改名）；损坏文件隔离改名留痕回 null，
/// 不静默当作无任务（异常必有落点，同离线队列口径）。
class FileTaskPackageStore {
  FileTaskPackageStore(this.dirPath);
  final String dirPath;

  File get _file => File('$dirPath/pda_task_package.json');

  Future<void> save(TaskPackage pkg) async {
    await Directory(dirPath).create(recursive: true);
    final tmp = File('${_file.path}.tmp');
    await tmp.writeAsString(jsonEncode(pkg.toJson()), flush: true);
    await tmp.rename(_file.path);
  }

  /// 读缓存；无文件回 null。仓库不一致回 null（换仓不串用旧包）。
  Future<TaskPackage?> load({required int warehouseId}) async {
    if (!await _file.exists()) return null;
    try {
      final decoded = jsonDecode(await _file.readAsString());
      final pkg = TaskPackage.fromJson(
        (decoded as Map).cast<String, dynamic>(),
      );
      return pkg.warehouseId == warehouseId ? pkg : null;
    } catch (_) {
      try {
        await _file.rename(
          '${_file.path}.bad-${DateTime.now().millisecondsSinceEpoch}',
        );
      } catch (_) {}
      return null;
    }
  }
}
