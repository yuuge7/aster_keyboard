import 'package:aster_keyboard/app/aster_app.dart';
import 'package:aster_keyboard/app/settings_screen.dart';
import 'package:aster_keyboard/services/keyboard_bridge.dart';
import 'package:aster_keyboard/services/keyboard_settings.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  setUpAll(() async {
    await (FontLoader('Roboto')
          ..addFont(rootBundle.load('assets/fonts/roboto-regular.ttf'))
          ..addFont(rootBundle.load('assets/fonts/roboto-bold.ttf')))
        .load();
    await (FontLoader(
      'MaterialIcons',
    )..addFont(rootBundle.load('fonts/MaterialIcons-Regular.otf'))).load();
  });
  final calls = <String>[];
  var preferences = <String, Object?>{};
  setUp(() {
    calls.clear();
    preferences = {...KeyboardSettings.defaults, 'appVersion': '1.2.0'};
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(KeyboardBridge.channel, (call) async {
          calls.add(call.method);
          if (call.method == 'getStatus') {
            return {'enabled': true, 'selected': true, 'apiLevel': 36};
          }
          if (call.method == 'getSettings' ||
              call.method == 'chooseWallpaper') {
            return preferences;
          }
          if (call.method == 'consumeSettingsRequest') return false;
          if (call.method == 'updateSettings') {
            preferences.addAll(
              Map<String, Object?>.from(call.arguments as Map),
            );
            return preferences;
          }
          return null;
        });
  });
  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(KeyboardBridge.channel, null);
  });

  testWidgets('Reflects native activation and opens the real typing screen', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(430, 932);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(const AsterApp());
    await tester.pumpAndSettle();
    expect(find.text('Aster is ready'), findsOneWidget);
    expect(calls, contains('getStatus'));
    await tester.tap(find.text('Try it'));
    await tester.pumpAndSettle();
    await tester.enterText(
      find.byKey(const Key('messageField')),
      'Hello from Aster',
    );
    expect(find.text('Hello from Aster'), findsOneWidget);
    await tester.tap(find.text('Privacy'));
    await tester.pumpAndSettle();
    expect(find.text('Offline by design'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Setup fits a small phone and renders the setup screenshot', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(360, 740);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(const AsterApp());
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    await expectLater(
      find.byType(AsterApp),
      matchesGoldenFile('goldens/setup.png'),
    );
  });

  testWidgets('A platform failure leaves a usable recovery screen', (
    tester,
  ) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(KeyboardBridge.channel, (call) async {
          throw PlatformException(code: 'unavailable');
        });
    await tester.pumpWidget(const AsterApp());
    await tester.pumpAndSettle();
    expect(find.textContaining('Could not check Android'), findsOneWidget);
    expect(find.byTooltip('Refresh keyboard status'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Setup and privacy remain usable in landscape', (tester) async {
    tester.view.physicalSize = const Size(740, 360);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(const AsterApp());
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    await tester.tap(find.text('Privacy'));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'Dark theme and typing controls persist through the native bridge',
    (tester) async {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      await tester.pumpWidget(const AsterApp());
      await tester.pumpAndSettle();
      await tester.tap(find.text('Settings'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('Dark'));
      await tester.tap(find.text('Dark'));
      await tester.pumpAndSettle();
      expect(preferences['theme'], 'dark');
      expect(
        Theme.of(tester.element(find.text('Dark'))).brightness,
        Brightness.dark,
      );
      await tester.scrollUntilVisible(
        find.byKey(const ValueKey('setting-autoCapitalization')),
        300,
        scrollable: find
            .descendant(
              of: find.byKey(const PageStorageKey('keyboardSettings')),
              matching: find.byType(Scrollable),
            )
            .first,
      );
      await tester.tap(
        find.byKey(const ValueKey('setting-autoCapitalization')),
      );
      await tester.pumpAndSettle();
      expect(preferences['autoCapitalization'], false);
      expect(calls, contains('updateSettings'));
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('Wallpaper cancellation leaves settings intact', (tester) async {
    await tester.pumpWidget(const AsterApp());
    await tester.pumpAndSettle();
    await tester.tap(find.text('Settings'));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.byKey(const Key('chooseWallpaper')));
    await tester.tap(find.byKey(const Key('chooseWallpaper')));
    await tester.pumpAndSettle();
    expect(calls, contains('chooseWallpaper'));
    expect(find.text('Remove wallpaper'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Settings preview fits a small phone in dark mode', (
    tester,
  ) async {
    preferences['theme'] = 'dark';
    preferences['language'] = 'ro';
    tester.view.physicalSize = const Size(360, 740);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    await tester.pumpWidget(const AsterApp());
    await tester.pumpAndSettle();
    await tester.tap(find.text('Settings'));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
    await expectLater(
      find.byType(AsterApp),
      matchesGoldenFile('goldens/settings-dark.png'),
    );
  });

  testWidgets('Rejected settings stay unchanged and show a recoverable error', (
    tester,
  ) async {
    await tester.pumpWidget(const AsterApp());
    await tester.pumpAndSettle();
    await tester.tap(find.text('Settings'));
    await tester.pumpAndSettle();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(KeyboardBridge.channel, (call) async {
          if (call.method == 'updateSettings') {
            throw PlatformException(
              code: 'save_failed',
              message: 'Settings could not be saved. Try again.',
            );
          }
          return preferences;
        });
    await tester.ensureVisible(find.text('Dark'));
    await tester.tap(find.text('Dark'));
    await tester.pumpAndSettle();
    expect(preferences['theme'], 'system');
    expect(
      find.text('Settings could not be saved. Try again.'),
      findsOneWidget,
    );
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'Personal dictionary validates words and saves explicit additions',
    (tester) async {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      await tester.pumpWidget(const AsterApp());
      await tester.pumpAndSettle();
      await tester.tap(find.text('Settings'));
      await tester.pumpAndSettle();
      await tester.scrollUntilVisible(
        find.text('Personal dictionary'),
        400,
        scrollable: find
            .descendant(
              of: find.byKey(const PageStorageKey('keyboardSettings')),
              matching: find.byType(Scrollable),
            )
            .first,
      );
      await tester.tap(find.text('Personal dictionary'));
      await tester.pumpAndSettle();
      await tester.enterText(
        find.byKey(const ValueKey('dictionary-en')),
        'two words',
      );
      await tester.tap(find.text('Save words'));
      await tester.pumpAndSettle();
      expect(find.textContaining('Only letters'), findsOneWidget);
      await tester.enterText(
        find.byKey(const ValueKey('dictionary-en')),
        'Alexandra\nȘtefan',
      );
      await tester.tap(find.text('Save words'));
      await tester.pumpAndSettle();
      expect(preferences['personalWordsEn'], 'Alexandra\nȘtefan');
      expect(find.byType(AlertDialog), findsNothing);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('A fresh companion session reloads saved appearance', (
    tester,
  ) async {
    preferences['theme'] = 'dark';
    preferences['language'] = 'ro';
    await tester.pumpWidget(const AsterApp());
    await tester.pumpAndSettle();
    await tester.pumpWidget(const SizedBox.shrink());
    await tester.pumpAndSettle();
    await tester.pumpWidget(const AsterApp());
    await tester.pumpAndSettle();
    expect(
      tester.widget<MaterialApp>(find.byType(MaterialApp)).themeMode,
      ThemeMode.dark,
    );
    expect(calls.where((call) => call == 'getSettings').length, 2);
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'Key appearance and hold timing controls save through the shared store',
    (tester) async {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      await tester.pumpWidget(const AsterApp());
      await tester.pumpAndSettle();
      await tester.tap(find.text('Settings'));
      await tester.pumpAndSettle();
      final scrollable = find
          .descendant(
            of: find.byKey(const PageStorageKey('keyboardSettings')),
            matching: find.byType(Scrollable),
          )
          .first;
      Future<void> reveal(String key) async {
        final target = find.byKey(ValueKey('setting-$key'));
        await tester.scrollUntilVisible(target, 250, scrollable: scrollable);
        await Scrollable.ensureVisible(tester.element(target), alignment: .4);
        await tester.pumpAndSettle();
      }

      await reveal('secondarySymbols');
      await tester.tap(find.byKey(const ValueKey('setting-secondarySymbols')));
      await tester.pumpAndSettle();
      expect(preferences['secondarySymbols'], false);
      await reveal('keyBorders');
      await tester.tap(find.byKey(const ValueKey('setting-keyBorders')));
      await tester.pumpAndSettle();
      expect(preferences['keyBorders'], true);
      for (final key in ['keySpacing', 'keyCornerRadius', 'longPressDelay']) {
        await reveal(key);
        final old = preferences[key] as int;
        await tester.drag(
          find.byKey(ValueKey('setting-$key')),
          const Offset(120, 0),
        );
        await tester.pumpAndSettle();
        expect(preferences[key], isA<int>());
        expect(preferences[key] as int, greaterThan(old));
      }
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('Romanian preview keeps the compact letter layout', (
    tester,
  ) async {
    Future<void> preview(String language, {bool numbers = false}) async {
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: SingleChildScrollView(
              child: SizedBox(
                width: 320,
                child: KeyboardPreview(
                  settings: KeyboardSettings({
                    'language': language,
                    'numberRow': numbers,
                  }),
                ),
              ),
            ),
          ),
        ),
      );
      await tester.pumpAndSettle();
    }

    await preview('en');
    final englishHeight = tester.getSize(find.byType(KeyboardPreview)).height;
    await preview('ro');
    expect(tester.getSize(find.byType(KeyboardPreview)).height, englishHeight);
    await preview('ro', numbers: true);
    expect(
      tester.getSize(find.byType(KeyboardPreview)).height,
      greaterThan(englishHeight),
    );
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'Toolbar and clipboard preferences save through the native bridge',
    (tester) async {
      await tester.pumpWidget(const AsterApp());
      await tester.pumpAndSettle();
      await tester.tap(find.text('Settings'));
      await tester.pumpAndSettle();
      final scrollable = find
          .descendant(
            of: find.byKey(const PageStorageKey('keyboardSettings')),
            matching: find.byType(Scrollable),
          )
          .first;
      for (final key in ['showToolbar', 'clipboardHistoryEnabled']) {
        final target = find.byKey(ValueKey('setting-$key'));
        await tester.scrollUntilVisible(target, 300, scrollable: scrollable);
        await Scrollable.ensureVisible(tester.element(target), alignment: .4);
        await tester.pumpAndSettle();
        await tester.tap(target);
        await tester.pumpAndSettle();
      }
      expect(preferences['showToolbar'], false);
      expect(preferences['clipboardHistoryEnabled'], true);
      expect(tester.takeException(), isNull);
    },
  );
  testWidgets('One-handed position saves and survives reopening settings', (
    tester,
  ) async {
    await tester.pumpWidget(const AsterApp());
    await tester.pumpAndSettle();
    await tester.tap(find.text('Settings'));
    await tester.pumpAndSettle();
    final target = find.byKey(const ValueKey('setting-oneHanded'));
    final scrollable = find
        .descendant(
          of: find.byKey(const PageStorageKey('keyboardSettings')),
          matching: find.byType(Scrollable),
        )
        .first;
    await tester.scrollUntilVisible(target, 300, scrollable: scrollable);
    await tester.tap(find.descendant(of: target, matching: find.text('Right')));
    await tester.pumpAndSettle();
    expect(preferences['oneHanded'], 'right');
    await tester.tap(find.text('Try it'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Settings'));
    await tester.pumpAndSettle();
    expect(tester.widget<SegmentedButton<String>>(target).selected, {'right'});
    expect(tester.takeException(), isNull);
  });

  testWidgets('Setup names the one remaining step when Aster is enabled', (
    tester,
  ) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(KeyboardBridge.channel, (call) async {
          if (call.method == 'getStatus') {
            return {'enabled': true, 'selected': false, 'apiLevel': 36};
          }
          if (call.method == 'consumeSettingsRequest') return false;
          return preferences;
        });
    await tester.pumpWidget(const AsterApp());
    await tester.pumpAndSettle();
    expect(find.text('One more step'), findsOneWidget);
    expect(
      find.text('Choose Aster in Android’s keyboard picker.'),
      findsOneWidget,
    );
    expect(find.text('Two steps in Android Settings.'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'Maximum wallpaper dimming saved as a native float stays usable',
    (tester) async {
      // Android stores .85 as a float; an older native side returned 0.85f.toDouble().
      preferences['wallpaperPath'] = '/missing/keyboard-wallpaper.jpg';
      preferences['wallpaperDim'] = 0.8500000238418579;
      await tester.pumpWidget(const AsterApp());
      await tester.pumpAndSettle();
      await tester.tap(find.text('Settings'));
      await tester.pumpAndSettle();
      await tester.scrollUntilVisible(
        find.text('Wallpaper dimming'),
        300,
        scrollable: find
            .descendant(
              of: find.byKey(const PageStorageKey('keyboardSettings')),
              matching: find.byType(Scrollable),
            )
            .first,
      );
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
      final slider = tester.widget<Slider>(
        find.byWidgetPredicate(
          (widget) => widget is Slider && widget.max == .85,
        ),
      );
      expect(slider.value, .85);
    },
  );

  testWidgets(
    'Personal dictionary names invalid words and stays open until Android saves',
    (tester) async {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      var reject = true;
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(KeyboardBridge.channel, (call) async {
            if (call.method == 'getStatus') {
              return {'enabled': true, 'selected': true, 'apiLevel': 36};
            }
            if (call.method == 'consumeSettingsRequest') return false;
            if (call.method == 'updateSettings') {
              if (reject) {
                throw PlatformException(
                  code: 'invalid_setting',
                  message: 'Use up to 500 words per language.',
                );
              }
              preferences.addAll(
                Map<String, Object?>.from(call.arguments as Map),
              );
            }
            return preferences;
          });
      await tester.pumpWidget(const AsterApp());
      await tester.pumpAndSettle();
      await tester.tap(find.text('Settings'));
      await tester.pumpAndSettle();
      await tester.scrollUntilVisible(
        find.text('Personal dictionary'),
        400,
        scrollable: find
            .descendant(
              of: find.byKey(const PageStorageKey('keyboardSettings')),
              matching: find.byType(Scrollable),
            )
            .first,
      );
      await tester.tap(find.text('Personal dictionary'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Română'));
      await tester.pumpAndSettle();
      await tester.enterText(
        find.byKey(const ValueKey('dictionary-ro')),
        'Ștefan\nab1',
      );
      await tester.tap(find.text('English'));
      await tester.pumpAndSettle();
      await tester.enterText(
        find.byKey(const ValueKey('dictionary-en')),
        'Alexandra',
      );
      await tester.tap(find.text('Save words'));
      await tester.pumpAndSettle();
      // The error names the word and shows the language that contains it.
      expect(find.textContaining('Română: “ab1”'), findsOneWidget);
      expect(find.byKey(const ValueKey('dictionary-ro')), findsOneWidget);
      await tester.enterText(
        find.byKey(const ValueKey('dictionary-ro')),
        'Ștefan',
      );
      await tester.tap(find.text('Save words'));
      await tester.pumpAndSettle();
      expect(find.byType(AlertDialog), findsOneWidget);
      expect(find.textContaining('were not saved'), findsOneWidget);
      expect(find.text('Ștefan'), findsOneWidget);
      expect(preferences['personalWordsRo'], '');
      reject = false;
      await tester.tap(find.text('Save words'));
      await tester.pumpAndSettle();
      expect(find.byType(AlertDialog), findsNothing);
      expect(preferences['personalWordsEn'], 'Alexandra');
      expect(preferences['personalWordsRo'], 'Ștefan');
      expect(tester.takeException(), isNull);
    },
  );
}
