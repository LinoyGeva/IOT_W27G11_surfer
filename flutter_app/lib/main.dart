import 'dart:async';

import 'package:firebase_auth/firebase_auth.dart';
import 'package:firebase_core/firebase_core.dart';
import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'accounts.dart';
import 'preferences.dart';
import 'shell.dart';
import 'browser_timezone.dart'
    if (dart.library.js_interop) 'browser_timezone_web.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  const emulator = bool.fromEnvironment(
    'USE_FIREBASE_EMULATORS',
    defaultValue: true,
  );
  const project = String.fromEnvironment(
    'FIREBASE_PROJECT_ID',
    defaultValue: 'demo-aerovision',
  );
  const key = String.fromEnvironment('FIREBASE_API_KEY');
  const appId = String.fromEnvironment('FIREBASE_APP_ID');
  if (!emulator &&
      (project.startsWith('demo-') || key.isEmpty || appId.isEmpty)) {
    runApp(
      const MaterialApp(
        home: Scaffold(
          body: Center(
            child: Text('Configure Firebase before starting this build.'),
          ),
        ),
      ),
    );
    return;
  }
  await Firebase.initializeApp(
    options: const FirebaseOptions(
      apiKey: emulator ? 'demo-api-key' : key,
      appId: emulator ? '1:1234567890:web:aerovision' : appId,
      messagingSenderId: String.fromEnvironment(
        'FIREBASE_SENDER_ID',
        defaultValue: '1234567890',
      ),
      projectId: project,
      authDomain: '$project.firebaseapp.com',
    ),
  );
  if (emulator) await FirebaseAuth.instance.useAuthEmulator('127.0.0.1', 9099);
  runApp(const AeroVision());
}

class AeroVision extends StatefulWidget {
  const AeroVision({super.key});
  @override
  State<AeroVision> createState() => _AeroVisionState();
}

class _AeroVisionState extends State<AeroVision> {
  final navigator = GlobalKey<NavigatorState>();
  late final DashboardApi api = DashboardApi(FirebaseAuth.instance);
  late final PreferencesStore preferences = PreferencesStore(api);
  StreamSubscription<User?>? authSubscription;
  StreamSubscription<void>? updates;
  Json? me;
  String? error;
  bool loading = true;
  bool authenticating = false;
  int generation = 0;

  @override
  void initState() {
    super.initState();
    preferences.addListener(updateAppearance);
    authSubscription = api.auth.authStateChanges().listen((_) {
      if (!authenticating) unawaited(refresh());
    });
    updates = api.changes.listen((_) {}, onError: (_) => unawaited(refresh()));
  }

  Future<void> refresh() async {
    final current = ++generation;
    api.stopUpdates();
    navigator.currentState?.popUntil((route) => route.isFirst);
    setState(() {
      me = null;
      error = null;
      loading = true;
    });
    preferences.clear();
    if (api.auth.currentUser == null) {
      setState(() => loading = false);
      return;
    }
    try {
      final result = await api.request('GET', '/me');
      final settings = await api.request(
        'GET',
        '/settings?timezone=${Uri.encodeQueryComponent(browserTimezone())}',
      );
      if (!mounted || current != generation) return;
      preferences.accept(settings);
      setState(() => me = result);
      api.startUpdates();
    } on ApiException catch (failure) {
      if (mounted && current == generation) {
        setState(
          () => error = failure.code == 'PROFILE_REQUIRED'
              ? 'PROFILE_REQUIRED'
              : failure.message,
        );
      }
    } finally {
      if (mounted && current == generation) setState(() => loading = false);
    }
  }

  Future<void> authenticate(
    bool signup,
    String email,
    String password,
    String name,
    String role,
  ) async {
    authenticating = true;
    try {
      if (signup) {
        await api.auth.createUserWithEmailAndPassword(
          email: email,
          password: password,
        );
        await api.request('POST', '/registration', {
          'display_name': name,
          'user_type': role,
        });
        await api.auth.currentUser!.sendEmailVerification();
      } else {
        await api.auth.signInWithEmailAndPassword(
          email: email,
          password: password,
        );
      }
    } catch (_) {
      authenticating = false;
      if (api.auth.currentUser != null) await refresh();
      rethrow;
    }
    authenticating = false;
    await refresh();
  }

  Future<void> signOut() async {
    generation++;
    api.stopUpdates();
    setState(() {
      me = null;
      error = null;
      loading = true;
    });
    preferences.clear();
    await api.auth.signOut();
  }

  void updateAppearance() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    unawaited(authSubscription?.cancel());
    unawaited(updates?.cancel());
    preferences.removeListener(updateAppearance);
    preferences.dispose();
    api.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final user = api.auth.currentUser;
    return MaterialApp(
      navigatorKey: navigator,
      title: 'AeroVision',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(seedColor: const Color(0xFF086B79)),
        scaffoldBackgroundColor: const Color(0xFFF4F8FA),
        useMaterial3: true,
      ),
      darkTheme: ThemeData(
        colorScheme: ColorScheme.fromSeed(
          seedColor: const Color(0xFF58C4D1),
          brightness: Brightness.dark,
        ),
        scaffoldBackgroundColor: const Color(0xFF0C1A23),
        useMaterial3: true,
      ),
      themeMode: preferences.theme == 'dark' ? ThemeMode.dark : ThemeMode.light,
      home: loading
          ? const Scaffold(body: Center(child: CircularProgressIndicator()))
          : user == null
          ? AuthPage(authenticate: authenticate, auth: api.auth)
          : error == 'PROFILE_REQUIRED'
          ? CompleteProfile(api: api, onSaved: refresh, signOut: signOut)
          : error != null
          ? Scaffold(
              body: Center(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(error!),
                    const SizedBox(height: 16),
                    FilledButton(
                      onPressed: refresh,
                      child: const Text('Retry'),
                    ),
                    TextButton(
                      onPressed: signOut,
                      child: const Text('Sign out'),
                    ),
                  ],
                ),
              ),
            )
          : DashboardShell(
              key: ValueKey(user.uid),
              api: api,
              me: me!,
              preferences: preferences,
              profileSaved: (profile) =>
                  setState(() => me = {...me!, 'user': profile}),
              refreshProfile: refresh,
              signOut: signOut,
            ),
    );
  }
}
