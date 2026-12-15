import 'package:material_ui/material_ui.dart';

class LayoutGuard {
  final _checks = <Object, Future<bool> Function()>{};
  void register(Object owner, Future<bool> Function() check) =>
      _checks[owner] = check;
  void remove(Object owner) => _checks.remove(owner);
  Future<bool> confirmLeave() async {
    for (final check in List.of(_checks.values)) {
      if (!await check()) return false;
    }
    return true;
  }
}

class LayoutGuardScope extends InheritedWidget {
  const LayoutGuardScope({
    super.key,
    required this.guard,
    required super.child,
  });
  final LayoutGuard guard;
  static LayoutGuard? of(BuildContext context) =>
      context.dependOnInheritedWidgetOfExactType<LayoutGuardScope>()?.guard;
  @override
  bool updateShouldNotify(LayoutGuardScope oldWidget) =>
      guard != oldWidget.guard;
}
