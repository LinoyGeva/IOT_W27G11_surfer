import 'package:firebase_auth/firebase_auth.dart';
import 'package:material_ui/material_ui.dart';

import 'api.dart';

String accountError(Object error) {
  if (error is ApiException) return error.message;
  if (error is FirebaseAuthException) {
    return switch (error.code) {
      'email-already-in-use' =>
        'This email is already registered. Sign in or reset your password.',
      'invalid-email' => 'Enter a valid email address.',
      'weak-password' => 'Choose a stronger password.',
      'too-many-requests' => 'Too many attempts. Please wait and try again.',
      'network-request-failed' =>
        'Unable to connect. Check your network and retry.',
      _ => 'Unable to sign in. Check your details and try again.',
    };
  }
  return 'Something went wrong. Please retry.';
}

class AuthPage extends StatefulWidget {
  const AuthPage({super.key, required this.authenticate, required this.auth});
  final Future<void> Function(bool, String, String, String, String)
  authenticate;
  final FirebaseAuth auth;
  @override
  State<AuthPage> createState() => _AuthPageState();
}

class _AuthPageState extends State<AuthPage> {
  final form = GlobalKey<FormState>();
  final email = TextEditingController();
  final password = TextEditingController();
  final name = TextEditingController();
  bool signup = false, busy = false, visible = false;
  String role = 'surfer';
  String? error, notice;

  Future<void> submit() async {
    if (!form.currentState!.validate()) return;
    setState(() {
      busy = true;
      error = null;
      notice = null;
    });
    try {
      await widget.authenticate(
        signup,
        email.text.trim(),
        password.text,
        name.text.trim(),
        role,
      );
    } catch (failure) {
      if (mounted) setState(() => error = accountError(failure));
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> forgot() async {
    if (!email.text.contains('@')) {
      setState(() => error = 'Enter your email address first.');
      return;
    }
    setState(() {
      busy = true;
      error = null;
    });
    try {
      await widget.auth.sendPasswordResetEmail(email: email.text.trim());
      if (mounted) {
        setState(
          () => notice =
              'If this account exists, a password reset email has been sent.',
        );
      }
    } on FirebaseAuthException catch (failure) {
      if (mounted) {
        setState(() {
          if (failure.code == 'user-not-found') {
            notice =
                'If this account exists, a password reset email has been sent.';
          } else {
            error = accountError(failure);
          }
        });
      }
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  void dispose() {
    email.dispose();
    password.dispose();
    name.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    body: Center(
      child: SingleChildScrollView(
        padding: const EdgeInsets.all(24),
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 440),
          child: Card(
            child: Padding(
              padding: const EdgeInsets.all(28),
              child: Form(
                key: form,
                child: AutofillGroup(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      Icon(
                        Icons.sailing_rounded,
                        size: 48,
                        color: Theme.of(context).colorScheme.primary,
                      ),
                      const SizedBox(height: 12),
                      Text(
                        'AeroVision',
                        style: Theme.of(context).textTheme.headlineLarge,
                        textAlign: TextAlign.center,
                      ),
                      const SizedBox(height: 8),
                      Text(
                        signup
                            ? 'Create your training account'
                            : 'Welcome back',
                        textAlign: TextAlign.center,
                      ),
                      const SizedBox(height: 28),
                      if (signup) ...[
                        TextFormField(
                          controller: name,
                          decoration: const InputDecoration(
                            labelText: 'Display name',
                          ),
                          maxLength: 80,
                          autofillHints: const [AutofillHints.name],
                          validator: (value) => (value ?? '').trim().isEmpty
                              ? 'Enter a display name.'
                              : null,
                        ),
                        DropdownButtonFormField<String>(
                          initialValue: role,
                          decoration: const InputDecoration(
                            labelText: 'Account role',
                          ),
                          items: const [
                            DropdownMenuItem(
                              value: 'surfer',
                              child: Text('Surfer'),
                            ),
                            DropdownMenuItem(
                              value: 'coach',
                              child: Text('Coach'),
                            ),
                          ],
                          onChanged: busy
                              ? null
                              : (value) => setState(() => role = value!),
                        ),
                        const SizedBox(height: 12),
                      ],
                      TextFormField(
                        controller: email,
                        keyboardType: TextInputType.emailAddress,
                        autofillHints: const [AutofillHints.email],
                        decoration: const InputDecoration(labelText: 'Email'),
                        validator: (value) => !(value ?? '').contains('@')
                            ? 'Enter your email address.'
                            : null,
                      ),
                      const SizedBox(height: 12),
                      TextFormField(
                        controller: password,
                        obscureText: !visible,
                        autofillHints: [
                          signup
                              ? AutofillHints.newPassword
                              : AutofillHints.password,
                        ],
                        onFieldSubmitted: (_) {
                          if (!busy) submit();
                        },
                        decoration: InputDecoration(
                          labelText: 'Password',
                          suffixIcon: IconButton(
                            tooltip: visible
                                ? 'Hide password'
                                : 'Show password',
                            onPressed: () => setState(() => visible = !visible),
                            icon: Icon(
                              visible ? Icons.visibility_off : Icons.visibility,
                            ),
                          ),
                        ),
                        validator: (value) => (value ?? '').isEmpty
                            ? 'Enter your password.'
                            : signup && value!.length < 8
                            ? 'Use at least 8 characters.'
                            : null,
                      ),
                      if (error != null)
                        Padding(
                          padding: const EdgeInsets.only(top: 16),
                          child: Text(
                            error!,
                            style: TextStyle(
                              color: Theme.of(context).colorScheme.error,
                            ),
                          ),
                        ),
                      if (notice != null)
                        Padding(
                          padding: const EdgeInsets.only(top: 16),
                          child: Text(notice!),
                        ),
                      const SizedBox(height: 24),
                      FilledButton(
                        onPressed: busy ? null : submit,
                        child: Text(
                          busy
                              ? 'Please wait…'
                              : signup
                              ? 'Sign up'
                              : 'Sign in',
                        ),
                      ),
                      TextButton(
                        onPressed: busy
                            ? null
                            : () => setState(() {
                                signup = !signup;
                                error = null;
                                notice = null;
                              }),
                        child: Text(
                          signup
                              ? 'Already registered? Sign in'
                              : 'Create an account',
                        ),
                      ),
                      if (!signup)
                        TextButton(
                          onPressed: busy ? null : forgot,
                          child: const Text('Forgot password'),
                        ),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    ),
  );
}

class CompleteProfile extends StatefulWidget {
  const CompleteProfile({
    super.key,
    required this.api,
    required this.onSaved,
    required this.signOut,
  });
  final DashboardApi api;
  final Future<void> Function() onSaved, signOut;
  @override
  State<CompleteProfile> createState() => _CompleteProfileState();
}

class _CompleteProfileState extends State<CompleteProfile> {
  final name = TextEditingController();
  String role = 'surfer';
  bool busy = false;
  String? error;
  @override
  void dispose() {
    name.dispose();
    super.dispose();
  }

  Future<void> save() async {
    setState(() {
      busy = true;
      error = null;
    });
    try {
      await widget.api.request('POST', '/registration', {
        'display_name': name.text.trim(),
        'user_type': role,
      });
      await widget.onSaved();
    } catch (failure) {
      if (mounted) setState(() => error = accountError(failure));
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    body: Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 440),
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                'Complete your profile',
                style: Theme.of(context).textTheme.headlineMedium,
              ),
              const SizedBox(height: 12),
              const Text(
                'Your sign-in account is ready. Add your AeroVision profile to continue.',
              ),
              TextField(
                controller: name,
                maxLength: 80,
                decoration: const InputDecoration(labelText: 'Display name'),
              ),
              DropdownButton<String>(
                value: role,
                isExpanded: true,
                items: const [
                  DropdownMenuItem(value: 'surfer', child: Text('Surfer')),
                  DropdownMenuItem(value: 'coach', child: Text('Coach')),
                ],
                onChanged: busy
                    ? null
                    : (value) => setState(() => role = value!),
              ),
              if (error != null) Text(error!),
              FilledButton(
                onPressed: busy ? null : save,
                child: const Text('Save profile'),
              ),
              TextButton(
                onPressed: busy ? null : widget.signOut,
                child: const Text('Sign out'),
              ),
            ],
          ),
        ),
      ),
    ),
  );
}
