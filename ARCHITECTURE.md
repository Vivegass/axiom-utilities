# ARCHITECTURE.md — Axiom Utilities

> Документ зафиксирован агентом по фактическому состоянию репозитория (HEAD `33ff83f`).
> Обновлён по фактическому состоянию рабочего дерева после добавления автообновлений блоков
> (`DispatcherMixin`, `ClientLevelMixin`, `BlockUpdateOptions`, `TickSpreadTracker`) и чистки
> перед миграцией на мультиверсионную сборку (Java 17..25): удалены временные артефакты
> (`1.txt`, стаб `org.jetbrains.annotations` — он не нужен, Axiom-аннотации CLASS-retention
> и javac их игнорирует), весь наш Java-код проверен на синтаксис ≤ Java 17
> (record-паттерн `instanceof StringTag(...)` в `GlobalPresets` переписан на обычный
> instanceof-паттерн), сборка идёт через `bash build.sh`, выходной jar не содержит посторонних
> пакетов (`org/` и др.).

---

### 0. Краткая сводка для ИИ-агентов (AI Context Cheat Sheet)

- **Суть проекта**: `Axiom Utilities` — неофициальный клиентский QoL-аддон для редактора **Axiom** (Moulberry) под Minecraft 26.3 / Fabric Loader. Добавляет: чекбокс *Offset target point* для всех инструментов, *Paint in air next to blocks* (+ *Layer thickness* 1–6) для трёх Painter-инструментов, *Target fluids* / *Target non-solid blocks* (прицеливание сквозь жидкости и несолидные блоки), секцию **Utilities** (подгруппы **Placement / Updates**) в Tool Options с автоматическим *Trigger block updates* (+ опциональный серверный *tick*) после каждой правки мира, секцию **Global presets** в Tool Options (пресеты настроек кисти/размещения/маски/активного блока в `.nbt`-файлах) и **блок-пипетку** в диалоге Select Block.
- **Точки входа**: их **нет** — в `fabric.mod.json` отсутствует ключ `entrypoints`. Мод запускается **исключительно через миксины** в классы Axiom и ванильный `ClientLevel` (`dev/axiomutilities/mixin/*`) и статические инициализаторы (`PlacementOptions`/`BlockUpdateOptions` сами подгружают конфиг при первом обращении). Главные классы: `dev.axiomutilities.AxiomUtilities` (константы, миграция конфига), `PlacementOptions`, `AirLayerMask`, `Eyedropper`, `BlockUpdateOptions`, `TickSpreadTracker`, `presets.GlobalPresets`, `presets.GlobalPresetsUI`.
- **Инварианты и запреты**:
  - Мод **не зависит от Fabric API** — только Fabric Loader. Никаких регистраций реестров, `CustomPayload`, Data Components, datagen — их здесь просто нет.
  - Всё «живёт» внутри чужого ImGui-UI Axiom; новые функции добавляются как **новый миксин в окно Axiom + новый класс-состояние в `dev.axiomutilities`**, а не как отдельные экраны/кейбинды.
  - Все миксины пишутся с `remap = false` (ванилла 26.3 деобфусцирована) и кладутся в секцию `"client"` `axiom_utilities.mixins.json`; `fabric.mod.json` имеет `"environment": "client"` — на dedicated server мод не грузится.
  - Сборка — **plain `javac` через `build.sh`**, НЕ Loom/Gradle. Gradle есть только в `publish/` для загрузки на CurseForge/Modrinth.
  - Жёсткая привязка к **Axiom 6.1.x – 6.2.x** (`depends: ">=6.1.5 <6.3"`) + рефлексия в приватные поля Axiom — любое обновление Axiom требует ревизии миксинов и рефлексивных точек.

---

### 1. Стек, сборка и конфигурация

**Важно**: мод собирается **мультиверсионно через Gradle + Stonecutter** из одного общего дерева
`src/` — сразу для 8 версий Minecraft: `1.20.1`, `1.21.1`, `1.21.4`, `1.21.8`, `1.21.11`, `26.1`,
`26.2`, `26.3`. Точка входа сборки — `bash build.sh` (тонкая обёртка над `./gradlew`).

#### 1.1 Сборка — Gradle 9.9.1 + Stonecutter 0.10.1 + Fabric Loom 1.19.7

| Аспект | Факт |
|---|---|
| Точка входа | `bash build.sh` (без аргументов — все 8 версий; аргументы передаются в `./gradlew`, напр. `bash build.sh :26.3:build`) |
| Планировщик | Stonecutter 0.10.1 (`settings.gradle.kts`): узлы `versions/<mc>/`, активная версия `26.3` (`stonecutter.gradle.kts`) |
| Loom | `dev.kikugie.loom-back-compat` 0.4.3 применяет `net.fabricmc.fabric-loom-remap` (ремап, 1.20.1–1.21.11) или `net.fabricmc.fabric-loom` (без ремапа, 26.x); версия — `loomx.loom_version` в `stonecutter.properties.toml` |
| Маппинги | Mojang official (`loomx.applyMojangMappings()`) на 1.20–1.21; 26.x деобфусцированы |
| Axiom | `libs/Axiom-6.*-for-MC<ver>.jar` (при нескольких версиях выбирается новейшая — сейчас 6.2.0 рядом с 6.1.5): `modCompileOnly(files(...))` на 1.20–1.21 (Loom ремапит intermediary→Mojmap), `compileOnly(files(...))` на 26.x |
| Java | toolchain: 17 (1.20.1), 21 (1.21.x), 25 (26.x); foojay-resolver докачивает недостающие JDK |
| Выход | `versions/<mc>/build/libs/axiom-utilities-<mod_version>+mc<mc>.jar`, копии — в `build/release/` (задача `buildAndCollect`) |
| Версионность кода | Stonecutter-директивы `//?` в `BlockUpdateOptions` (updateShape/getMinY/LevelAccessor/environmentAttributes), `GlobalPresets`+`NbtCompat` (NbtIo, CompoundTag-геттеры), `PlacementOptions`, `ClientLevelMixin`/`RayCasterMixin` (remap + дескриптор `class_1937`/`Level`) |

Для этой машины в `build.sh` выставляется `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true`:
без него Java не может установить TCP-соединение клиент ↔ демон Gradle (сломанный dual-stack loopback).

#### 1.2 `fabric.mod.json` — шаблон `src/main/resources/fabric.mod.json`

В репозитории лежит шаблон с плейсхолдерами (`${mod_id}`, `${mod_version}`, `${minecraft_dependency}`,
`${java_version}`, ...), который заполняется задачей `processResources` из `stonecutter.properties.toml`
на каждую версию. Содержимое по версии: `environment: "client"`, `entrypoints` отсутствует
(инициализация целиком через миксины и static-init), `mixins: ["axiom_utilities.mixins.json"]`,
`accessWidener` отсутствует, `depends`: `fabricloader >=0.16.0`, `minecraft` — диапазон узла
(напр. `>=26.3 <27`), `java >=17|21|25`, `axiom >=6.1.5 <6.3`, `icon: assets/axiom_utilities/icon.png`.

#### 1.3 `mod.properties`

Исторический источник метаданных: `mod_version`, `minecraft_version`, `author`, ссылки.
Gradle-сборка читает те же значения из `stonecutter.properties.toml` (держите их синхронно);
`publish/build.gradle.kts` может читать `mod.properties` по-прежнему.

#### 1.4 Gradle-проект публикации — `publish/`

- `publish/settings.gradle.kts`: только `gradlePluginPortal()`, root `axiom-utilities-publish`.
- `publish/build.gradle.kts`: плагин **`me.modmuss50.mod-publish-plugin` 2.2.1**; таск `publishMods` заливает **уже собранный** `../build/libs/*.jar` на CurseForge (projectId `1824561`) и Modrinth (projectId `72svSPXp`); токены только из env (`CURSEFORGE_TOKEN`, `MODRINTH_TOKEN`); `dryRun` по умолчанию, реальная публикация с `-Prelease`; выбор платформ `-Pplatforms=curseforge|modrinth`; changelog вырезается из `CHANGELOG.md` по заголовку версии.
- Wrapper: **Gradle 9.9.1** (тот же wrapper скопирован в корень для сборки мода).
- Loom в корне репозитория: `fabric-loom` / `fabric-loom-remap` 1.19.7 (через `loom-back-compat`) для сборки мода; в `publish/` Loom не используется.

#### 1.5 Конфиг-файлы в рантайме

- `config/axiom-utilities/placement.json` (GSON pretty-print) — per-tool чекбоксы/толщина (см. §3).
- `config/axiom-utilities/updates.json` (GSON pretty-print) — чекбоксы `triggerUpdates` / `tickBlocks` (см. §3.2).
- `config/axiom-utilities/presets/*.nbt` (сжатый NBT) — пресеты; `presets/.view` — режим отображения (`grid`/`list`).
- Миграция старого имени мода «Axiom Brush Offset»: `axiom-brush-offset.json` → `placement.json`, `axiom-global-presets/` → `presets/` (`AxiomUtilities.migrateOldConfig`, AxiomUtilities.java:27–40).

---

### 2. Фактическое дерево проекта

```text
axiom-utilities/
├── ARCHITECTURE.md                  ← этот документ
├── build.sh                         ← точка входа сборки (обёртка над ./gradlew; без аргументов — все 8 версий)
├── settings.gradle.kts              ← Stonecutter 0.10.1: 8 узлов версий + loom-back-compat + foojay
├── stonecutter.gradle.kts           ← контроллер: активная версия (26.3), порядок задач
├── build.gradle.kts                 ← общий скрипт узла: Loom, зависимости Axiom/loader, processResources
├── stonecutter.properties.toml      ← метаданные мода и per-версионные параметры (mc_compat и т.п.)
├── gradle.properties                ← параметры Gradle (jvmargs, preferIPv4Stack)
├── mod.properties                   ← исторические метаданные (publish); дублируют stonecutter.properties.toml
├── README.md, CHANGELOG.md, LICENSE, .gitattributes, .gitignore
├── src/
│   └── main/                        ← ЕДИНСТВЕННЫЙ source set; разделения main/client НЕТ
│       ├── java/dev/axiomutilities/
│       │   ├── AxiomUtilities.java          (константы, logger, миграция конфига)
│       │   ├── PlacementOptions.java        (per-tool настройки, JSON, сдвиг рейкаста, target fluids/non-solid)
│       │   ├── AirLayerMask.java            (MaskElement: воздушный слой у поверхности)
│       │   ├── Eyedropper.java              (пипетка для Select Block; рефлексия)
│       │   ├── BlockUpdateOptions.java      (автообновления блоков на Dispatcher.push: updateShape-каскад + тик-пакеты; OverlayLevelReader)
│       │   ├── TickSpreadTracker.java       (undo для серверного спреда жидкостей/песка; отложенные AxiomServerboundTickBlocks)
│       │   ├── mixin/
│       │   │   ├── RayCasterMixin.java
│       │   │   ├── ToolOptionsWindowMixin.java
│       │   │   ├── MaskManagerMixin.java
│       │   │   ├── SelectBlockWidgetMixin.java
│       │   │   ├── UserActionMixin.java
│       │   │   ├── WorldRenderHookMixin.java
│       │   │   ├── DispatcherMixin.java     (HEAD/TAIL push, tick, undo HEAD/TAIL у Axiom Dispatcher)
│       │   │   └── ClientLevelMixin.java    (перехват ванильного setServerVerifiedBlockState)
│       │   └── presets/
│       │       ├── GlobalPresets.java       (модель/список/сохранение/применение пресетов)
│       │       └── GlobalPresetsUI.java     (ImGui-секция «Global presets»)
│       └── resources/
│           ├── axiom_utilities.mixins.json
│           └── assets/axiom_utilities/icon.png
├── publish/                         ← отдельный Gradle-проект ТОЛЬКО для публикации
│   ├── build.gradle.kts, settings.gradle.kts, gradlew, gradlew.bat
│   ├── gradle/wrapper/              ← Gradle 9.9.1
│   └── build/publishMods/           ← артефакты прошлой публикации (jar + json)
├── versions/                        ← узлы Stonecutter (генерируются): versions/<mc>/gradle-проекты
│   └── <mc>/build/libs/             ← выходные jar: axiom-utilities-<ver>+mc<mc>.jar
├── tools/make_icon.py               ← рисует иконку (Pillow)
├── publishing/                      ← иконки/скриншоты для README и сторов
└── build/release/                   ← собранные jar всех 8 версий (buildAndCollect)
```

Пакеты: `dev.axiomutilities`, `dev.axiomutilities.mixin`, `dev.axiomutilities.presets`. Других пакетов нет.

---

### 3. Карта модулей

#### 3.1 Инициализация и порядок загрузки на старте

1. Fabric Loader читает `fabric.mod.json`; из-за `"environment": "client"` и `depends` на Axiom мод живёт только в клиенте с установленным Axiom.
2. **Entry-point'ов нет**: первым кодом мода становятся миксины, применяемые в классы Axiom при загрузке классов-целей.
3. Конфиг `placement.json` читается **статическим блоком** `PlacementOptions` (PlacementOptions.java:42–44) при первом обращении к классу; миграция старого конфига выполняется оттуда же.
4. Пресеты лениво читаются при первом открытии UI (`GlobalPresets.list()` → `reload()`), кэшируются в статическом поле.

[неочевидно] Точного момента, когда `PlacementOptions` гарантированно загружается, нет: если ни один миксин никогда не выполнится (например, Axiom отсутствует и конфиг `"required": false` глушит их), конфиг вообще не будет прочитан. Это осознанный дизайн «мод мёртв без Axiom».

#### 3.2 Общая логика (`src/main/java/dev/axiomutilities`) — фактически клиентская, но в «main»

| Класс | Путь | Ответственность |
|---|---|---|
| `AxiomUtilities` | `src/main/java/dev/axiomutilities/AxiomUtilities.java` | `MOD_ID`, SLF4J-логгер `Axiom Utilities`, `CONFIG_DIR = config/axiom-utilities/`; разовая миграция конфигов пре-релиза «Axiom Brush Offset» (synchronized, one-shot). |
| `PlacementOptions` | `src/main/java/dev/axiomutilities/PlacementOptions.java` | Ядро аддона. Три per-tool карты (`ConcurrentHashMap`): `OFFSET`, `AIR_LAYER`, `THICKNESS` (ключ — `tool.getClass().getName()`). Определяет, каким инструментам какие опции показывать (`supportsOffset` исключает `ModellingTool`/`ShapeTool` — у них своя опция; `supportsAirLayer` — только `PainterTool`, `NoisePainterTool`, `GradientPainterTool`). Ключевой метод `apply(RaycastResult)` (стр. 116–125): сдвигает точку прицела на блок за гранью (`blockPos().relative(direction())`) — этот результат используется всеми инструментами через `RayCasterMixin`. Сохраняет/читает `placement.json` (GSON, поддержка и старого плоского формата 1.0.0). Запись своих настроек в NBT-пресет: `writeAddonSettings`/`loadAddonSettings` (`Offset`/`AirLayer`/`Thickness`). `activeTool()` — безопасное чтение `ToolManager` с гашением `RuntimeException`. |
| `AirLayerMask` | `src/main/java/dev/axiomutilities/AirLayerMask.java` | Реализация `com.moulberry.axiom.mask.MaskElement`. Конструктор пре-вычисляет все смещения в кубе радиуса `thickness` (упакованные x,y,z,d², отсортированы по расстоянию). `test()`: блок принимается, если у него **нет коллизии** (воздух/трава/цветы), он проходит пользовательскую маску и в пределах `thickness` от него есть блок **с коллизией** (probe через отдельный `MaskContext`). |
| `Eyedropper` | `src/main/java/dev/axiomutilities/Eyedropper.java` | Пипетка. Статическое состояние: активный/целевой `SelectBlockWidget`+id, результат `CustomBlockState`. `start/cancel/pick/deliver/render`. `pick()` берёт рейкаст **без** оффсета (`Tool.raycastBlock(false,true,false)`), маппит `BlockState` → `CustomBlockState` через `ServerCustomBlocks.getCustomOrVanillaStateFor`. `deliver()` пишет результат в приватное поле `SelectBlockWidget.resultState` **рефлексией** (стр. 75–79, поле кэшируется). `render()` рисует обводку блока под курсором через `Tool.renderRaycastOverlay`. |
| `BlockUpdateOptions` | `src/main/java/dev/axiomutilities/BlockUpdateOptions.java` | Автообновления блоков после каждой правки мира через `Dispatcher.push`. Вызывается из `DispatcherMixin` (`onPushHead`/`onPushTail`). **HEAD**: каскад `BlockState.updateShape` по изменённым позициям + их 6 соседям (BFS-очередь своих `LongQueue`/`LongSet`, лимит `MAX_CASCADED_UPDATES = 250_000`); чтение идёт через `OverlayLevelReader` (делегирует `ClientLevel`, но `getBlockState`/`getFluidState` сначала смотрят в `entry.forwards()` — мир ещё старый). Изменения пишутся в те же `forwards`/`backwards` буферы записи истории — всё остаётся отменяемым Ctrl+Z. **TAIL**: если включён `tickBlocks`, позиции (+ 1-блочная оболочка) уходят в отложенные `AxiomServerboundTickBlocks` (через `TickSpreadTracker`), сервер заставляет течь жидкости и падать песок; открывается tracking-сессия. Конфиг: `updates.json` (`triggerUpdates`, `tickBlocks`); `serverCanTickBlocks()` — singleplayer или протокол `TICK_BLOCKS`. |
| `TickSpreadTracker` | `src/main/java/dev/axiomutilities/TickSpreadTracker.java` | Делает серверный спред (растекание воды, падающий песок) **отменяемым**: `ClientLevelMixin` сообщает ему каждый серверно-подтверждённый `setServerVerifiedBlockState`; изменение принимается, если позиция в tracked-зоне или рядом с ней (зона растёт по цепочке спреда, лимит `MAX_TRACKED_POSITIONS = 100_000`); оригинальное состояние пишется в `entry.backwards()`, серверное — в `entry.forwards()`. Также гарантирует порядок: тик-пакеты держатся в очереди `Deferred` и отправляются из `Dispatcher.tick` только когда dispatch-очередь Axiom пуста (рефлексия `Dispatcher.dispatchTasks`, fallback — фиксированный барьер в тиках) и прошёл барьер тиков (в singleplayer `IntegratedServer.submit` асинхронен). Undo: на `Dispatcher.undo` сессия закрывается, по границе reverted-зоны отправляется тик-пакет оболочки (1 блок вокруг), чтобы не оставались фантомные потоки. Сессия завершается на новом `push`, `undo`, смене мира, idle-таймауте (100 тиков) или превышении лимита. |
| `presets.GlobalPresets` | `src/main/java/dev/axiomutilities/presets/GlobalPresets.java` | Модель пресетов. Один файл = один сжатый NBT (`NbtIo.readCompressed/writeCompressed`, `NbtAccounter.unlimitedHeap()`). Внутри: `Name`; `Tool` {Id, Class, Name, Settings} (через `tool.writeSettings`); `Placement` (identity + настройки аддона); `Mask` {Visual, Script, UseScript, Mode, WindowOpen} из `ToolMaskWindow.writeSettings(Script)` + `MaskManager.useLuaScript/mode[0]` + открыт ли `EditorWindowType.TOOL_MASKS`; `ActiveBlock` (строка из `ServerCustomBlocks.serialize`). `apply()` переключает инструмент (`ToolManager.setTool`), `reset()`+`loadSettings()`, восстанавливает маску (в т.ч. переключает вкладку окна масок рефлексией `switchMaskTab`, стр. 400–410) и активный блок (рефлексия `EditorUI.activeBlockHistory`, стр. 392–398). Обратная совместимость формата 1.2.0 (`Placement` внутри `Tool.Addon`, стр. 288–297). `findFirstBlock` — depth-first поиск первой строки `Block` в NBT для иконки тайла (обычный instanceof-паттерн `StringTag`, совместим с Java 17). Санитайзер имени файла (48 симв., юникод-буквы/цифры, «(2)» при коллизии). |
| `presets.GlobalPresetsUI` | `src/main/java/dev/axiomutilities/presets/GlobalPresetsUI.java` | Весь ImGui-UI секции: тулбар (List/Blocks, «This tool only», Refresh), список-комбо или грид тайлов (`ImGuiHelper.blockStateButton`, бейдж иконки инструмента через `EditorUI.icons` + `tool.iconChar()`, рамка выделения через `ImDrawList`), чекбоксы «что сохранить / что применить», попапы Overwrite/Delete, поле имени `ImString(64)`, строка-статус. Режим грида сохраняется в `presets/.view`. |

#### 3.3 Клиент (`client`)

**Отдельного source set `src/client` нет** — весь код лежит в `src/main`, но он клиентский по своей природе:

- Импорты `net.minecraft.client.Minecraft` (Eyedropper.java:10, MaskManagerMixin.java:8) допустимы только потому, что `"environment": "client"` в `fabric.mod.json` не даёт моду загрузиться на сервере.
- GUI целиком **ImGui** (форк Axiom: `imgui.moulberry92.*` — `ImGui`, `ImDrawList`, `ImFont`, `ImString`; плюс `com.moulberry.axiom.editor.ImGuiHelper`).
- HUD/рендер: только обводка пипетки через хук Axiom `WorldRenderHook.renderHook` (миксин), кейбиндов нет — ввод перехватывается через `UserAction`.

#### 3.4 Сеть (`network`)

**Сетевых пакетов нет вообще**: ни `C2S`, ни `S2C`, ни `CustomPayload`, ни `PayloadTypeRegistry`. Мод не добавляет ни серверной логики, ни синхронизации — он работает целиком на клиенте внутри editor-режима Axiom. [неочевидно] как Axiom сам синхронизирует операции — вне рамок этого репозитория.

#### 3.5 Инъекции (`mixin`) — сводная таблица

Файл `src/main/resources/axiom_utilities.mixins.json`: `"required": false` (мод деградирует мягко, если цели недоступны), `compatibilityLevel: JAVA_17`, `defaultRequire: 1`, все миксины в секции **`client`**. Целевые классы — в основном сторонний мод Axiom; `ClientLevelMixin` — единственный миксин в **ваниль** (`net.minecraft.client.multiplayer.ClientLevel`, безопасен т.к. сигнатура `setServerVerifiedBlockState` существует с 1.18+).

| Файл миксина | Целевой класс | Аннотации | Что меняет |
|---|---|---|---|
| `mixin/RayCasterMixin.java` | `com.moulberry.axiom.RayCaster` | `@Mixin(remap=false)`; `@Inject` в RETURN, cancellable на `raycast(Level,Vector3d,Vector3d,ZZZ)RaycastResult` | Если у активного инструмента включён offset и не активна пипетка — подменяет возвращаемый `RaycastResult` на сдвинутый за грань (`PlacementOptions.apply`); с *Target fluids/non-solid* рейкаст проходит сквозь жидкости/несолидные блоки к следующей цели. Точка, через которую проходят курсор-превью, клики и штрихи **всех** инструментов Axiom. |
| `mixin/ToolOptionsWindowMixin.java` | `com.moulberry.axiom.editor.windows.ToolOptionsWindow` | `@Inject(HEAD)` на `render` (подсказка пипетки); `@Inject` AFTER `Tool.displayImguiOptions()` в `render` | Рисует секцию **«Utilities»** с подгруппами **Placement** (чекбокс Offset; для painter-инструментов — «Paint in air next to blocks» + слайдер Layer thickness 1–6; *Target fluids* / *Target non-solid blocks* — прицеливание в водные/лавовые поверхности и несолидные блоки вроде травы) и **Updates** (чекбоксы *Trigger block updates* и *Tick blocks* → `BlockUpdateOptions`), затем секцию `GlobalPresetsUI.render`. Также ставит ImGui-tooltip пипетки каждый кадр. |
| `mixin/MaskManagerMixin.java` | `com.moulberry.axiom.mask.MaskManager` | `@Inject(HEAD, cancellable)` на `createSolidDestMask` | Полностью подменяет «маску только твёрдых блоков» для painter-штрихов на `AirLayerMask(userMask=MaskManager.getDestMask(), thickness, level)`, когда включён air-layer. |
| `mixin/SelectBlockWidgetMixin.java` | `com.moulberry.axiom.editor.widgets.SelectBlockWidget` | `@Inject(HEAD)` на `render(String,BlockList,int)` — доставка пипеткой; `@Inject` на `FIELD` `extraRender` ordinal 0 в том же методе — кнопка | Добавляет кнопку «Pick from world (pipette)» в диалог выбора блока; при рендере строки диалога доставляет подобранный блок в её состояние через `Eyedropper.deliver`. |
| `mixin/UserActionMixin.java` | `com.moulberry.axiom.UserAction` | `@Inject(HEAD, cancellable)` на `call` | Пока пипетка активна: ЛКМ/ПКМ → `Eyedropper.pick()` + `USED_STOP` (клик не доходит до инструмента), Esc → `Eyedropper.cancel()` + `USED_STOP`. |
| `mixin/WorldRenderHookMixin.java` | `com.moulberry.axiom.hooks.WorldRenderHook` | `@Inject(TAIL)` на `renderHook(AxiomWorldRenderContext)` | Рисует контур блока под курсором, пока активна пипетка (`Eyedropper.render`). |
| `mixin/DispatcherMixin.java` | `com.moulberry.axiom.world_modification.Dispatcher` | `@Mixin(remap=false)`; 5 инжектов, все `remap=false` | Единая точка всех правок мира. `push` **HEAD** → `BlockUpdateOptions.onPushHead` (каскад updateShape до применения в мир, дельты попадают в ту же запись Undo); `push` **TAIL** → `onPushTail` (отложенный тик-пакет + `TickSpreadTracker.beginTracking`); `tick` **TAIL** → `TickSpreadTracker.onClientTick` (флаш тик-пакетов, housekeeping сессии); `undo` **HEAD/TAIL** → остановка трекинга + тик оболочки reverted-зоны. |
| `mixin/ClientLevelMixin.java` | `net.minecraft.client.multiplayer.ClientLevel` (ваниль) | `@Mixin(remap=false)`; `@Inject(HEAD)` и `@Inject(TAIL)` на `setServerVerifiedBlockState(BlockPos, BlockState, int)` | Единственный миксин в ваниль: ловит серверно-подтверждённые изменения блоков (спред жидкостей, падающий песок) и передаёт их в `TickSpreadTracker` — собственные правки Axiom приходят целыми чанк-секциями и через этот метод не проходят, поэтому штрих не записывается дважды. |

#### 3.6 Ресурсы и Datagen

- `src/main/resources/axiom_utilities.mixins.json` — см. §3.5.
- `src/main/resources/assets/axiom_utilities/icon.png` — иконка мода (генерируется `tools/make_icon.py`, Pillow).
- **Datagen отсутствует полностью**: нет `fabric-datagen` entrypoint, нет `data/<modid>`, нет кодеков/провайдеров. `assets` — только иконка (никаких `lang`, `models`, `shaders`).
- Локализация: UI-строки смешаны — часть берётся из i18n Axiom (`AxiomI18n.get("axiom.tool.shape.placement_options")`, `...offset_when_placing` — переиспользование чужих ключей, ToolOptionsWindowMixin.java:50–54), часть — хардкод на английском.

---

### 4. Разбор интеграций со сторонними модами

#### 4.1 Список интегрируемых модов

| Мод | Тип зависимости | Где зафиксировано |
|---|---|---|
| **Axiom 6.1.x – 6.2.x** (Moulberry) | **обязательная** (`depends: ">=6.1.5 <6.3"`) | `stonecutter.properties.toml` (`deps.axiom`, шаблон `fabric.mod.json`); jar подкладывается в `libs/` для компиляции; Modrinth-метадата: `requires("axiom")` (publish/build.gradle.kts) |
| Fabric Loader | обязательная (`>=0.16.0`) | build.sh:76 |
| Fabric API | **отсутствует** (ни depends, ни compileOnly) | — |
| Minecraft | `~26.3`, Java `>=25` | build.sh:77–78 |

`Gradle`-зависимость на Axiom не декларируется (Gradle не собирает мод) — это classpath-зависимость через `libs/Axiom-*.jar` в `build.sh`.

#### 4.2 Механика связки с Axiom (три уровня проникновения)

1. **Прямые вызовы публичного API Axiom** (compile-time, ~25 классов):
   - `tools.*`: `Tool` (`writeSettings/loadSettings/reset/keybindId/name/iconChar/raycastBlock/renderRaycastOverlay`), `ToolManager` (`isToolActive/getCurrentTool/setTool/getTools`), конкретные инструменты `ModellingTool`, `ShapeTool`, `PainterTool`, `NoisePainterTool`, `GradientPainterTool` (PlacementOptions.java:8–15).
   - `mask.*`: `MaskManager` (`getDestMask`, публичные поля `useLuaScript`, `mode[0]`), `MaskElement`, `MaskContext` (`hasCollision/getX/Y/Z/setPosition`).
   - `editor.*`: `EditorUI` (в т.ч. статическое поле `icons`, `getUiScale`), `EditorWindowType.TOOL_MASKS` (`isOpen/setOpen`), `ImGuiHelper` (`separatorWithText`, `blockStateButton`), `windows.ToolOptionsWindow`, `windows.global_mask.ToolMaskWindow` (`writeSettings(Script)`, `loadSettings(Script)`), `palette.ActiveBlockHistory`, `widgets.SelectBlockWidget`, `BlockList`, `i18n.AxiomI18n`.
   - `custom_blocks.*`: `ServerCustomBlocks.getCustomOrVanillaStateFor/serialize/deserialize`, `CustomBlockState`.
   - `RayCaster.RaycastResult` (record: `blockPos/worldPos/direction/isSelection`), `UserAction` (+`ActionResult.USED_STOP`), `hooks.WorldRenderHook`, `render.AxiomWorldRenderContext`.
2. **Миксины во внутренности Axiom** (`remap = false`): 7 шт. + 1 в ваниль (`ClientLevelMixin`), см. §3.5 — перехват рейкаста, встраивание ImGui-секций в чужое окно, подмена маски штрихов, встраивание кнопки в чужой диалог, перехват ввода, встраивание в render-хук, автообновления блоков на `Dispatcher.push`/`undo`, захват серверно-подтверждённых изменений блоков.
3. **Java-рефлексия в приватные поля Axiom** (AW отсутствует):
   - `SelectBlockWidget.resultState` (Eyedropper.java:75–79) — возврат результата пипетки в строку диалога.
   - `EditorUI.activeBlockHistory` — static (GlobalPresets.java:392–398) — установка активного блока из пресета.
   - `ToolMaskWindow.switchMaskTab` — static int (GlobalPresets.java:400–410) — принудительное переключение вкладки «Mask»/«Scripting», т.к. окно выбирает источник маски по активной вкладке.
   - Все три поля кэшируются в статика; сбои логируются warn'ом и не роняют игру.

По сути мод — это **«UI-надстройка + перехватчики»**, встраивающаяся в чужой ImGui-интерфейс, а не независимый функционал: у него нет ни своих экранов, ни пакетов, ни команд.

#### 4.3 Безопасность загрузки

- **`NoClassDefFoundError` без Axiom**: классы мода импортируют Axiom напрямую, но загрузчик дотянется до них только через миксины/чужой код; при отсутствии Axiom `fabric.mod.json.depends.axiom` не даст моду загрузиться вовсе. Если же Axiom есть, но его внутренности изменились:
  - `axiom_utilities.mixins.json` имеет **`"required": false`** → провал применения миксинов не роняет игру (README:67: «affected feature just stops showing up»).
  - Внутри каждого инжекта `defaultRequire: 1` требует успех конкретной инъекции, если конфиг уже принят; при переименовании целевых методов Axiom это даст ошибку миксина, которую глушит `required:false` на уровне конфига. [неочевидно] точное поведение связки `required:false` × `defaultRequire:1` при отсутствующей цели зависит от версии Mixin (0.17.5) — на практике README описывает мягкую деградацию.
  - Рефлексия обёрнута в try/catch с warn-логом (Eyedropper.java:80–82, GlobalPresets.java:407–409); `activeBlockHistory()` бросает `ReflectiveOperationException` наверх, но вызовы обёрнуты в `try { } catch` в `save`/`apply`.
  - `PlacementOptions.activeTool()` гасит `RuntimeException` от `ToolManager` (PlacementOptions.java:107–113).
- **Защиты уровня `FabricLoader.isModLoaded(...)` нет нигде** — условная загрузка не используется; вся защита — это `depends` + `required:false` + try/catch.

---

### 5. Архитектурные схемы и потоки данных (Mermaid)

#### 5.1 Диаграмма компонентов

```mermaid
flowchart TD
    FL["Fabric Loader 0.16+"] --> FMJ["fabric.mod.json (generated by build.sh)<br/>environment=client, depends: axiom 6.1.x - 6.2.x"]
    FMJ --> MJ["axiom_utilities.mixins.json<br/>required=false, client-only"]

    subgraph MOD["Axiom Utilities (dev.axiomutilities)"]
        PO["PlacementOptions<br/>per-tool maps + placement.json"]
        ALM["AirLayerMask<br/>MaskElement impl"]
        EYE["Eyedropper<br/>pipette state"]
        GP["presets.GlobalPresets<br/>NBT preset store"]
        GPU["presets.GlobalPresetsUI<br/>ImGui section"]
        AU["AxiomUtilities<br/>logger + config dir + migration"]
        PO --> AU
        GP --> AU
    end

    MJ --> M1["RayCasterMixin"]
    MJ --> M2["ToolOptionsWindowMixin<br/>Utilities: Placement / Updates"]
    MJ --> M3["MaskManagerMixin"]
    MJ --> M4["SelectBlockWidgetMixin"]
    MJ --> M5["UserActionMixin"]
    MJ --> M6["WorldRenderHookMixin"]
    MJ --> M7["DispatcherMixin<br/>push/tick/undo"]
    MJ --> M8["ClientLevelMixin<br/>vanilla setServerVerifiedBlockState"]
    M7 --> BUO["BlockUpdateOptions<br/>updateShape cascade + tick packets"]
    M7 --> TST["TickSpreadTracker<br/>undoable server spread"]
    M8 --> TST

    subgraph AXIOM["Axiom 6.1.x - 6.2.x (com.moulberry.axiom)"]
        RC["RayCaster"]
        TOW["editor.windows.ToolOptionsWindow<br/>(ImGui)"]
        MM["mask.MaskManager"]
        SBW["editor.widgets.SelectBlockWidget"]
        UA["UserAction"]
        WRH["hooks.WorldRenderHook"]
    end

    M1 -->|"replace RaycastResult"| PO
    M2 -->|"render options"| PO
    M2 -->|"render section"| GPU
    GPU -->|"save/apply"| GP
    M3 -->|"swap dest mask"| ALM
    M4 --> EYE
    M5 --> EYE
    M6 --> EYE
    EYE -->|"reflection: resultState"| SBW
    PO -->|"uses"| RC
    ALM -->|"implements"| MM

    subgraph PUB["publish/ (Gradle 9.9.1, mod-publish-plugin)"]
        PM["publishMods task<br/>CurseForge + Modrinth"]
    end
    BS["build.sh (javac, JDK 25)"] --> JAR["build/libs/axiom-utilities-*.jar"]
    JAR --> PM
    MOD -.-> BS
```

#### 5.2 Сценарий 1: «Offset target point» (все инструменты)

```mermaid
sequenceDiagram
    participant P as "Player (mouse)"
    participant RC as "Axiom RayCaster"
    participant RM as "RayCasterMixin"
    participant PO as "PlacementOptions"
    participant T as "Axiom Tool"

    P->>RC: looks at a block face
    RC->>RM: raycast(...) returns RaycastResult
    RM->>PO: apply(result)
    PO->>PO: activeTool(), Eyedropper.isActive() guards
    alt "offset enabled for this tool"
        PO->>PO: new RaycastResult(blockPos.relative(direction()), ...)
        PO-->>RM: shifted result
        RM-->>RC: cir.setReturnValue(shifted)
    else "offset off / pipette active"
        PO-->>RM: original result (same reference)
    end
    RC->>T: tool uses the (possibly shifted) target point
    T->>P: cursor preview / stroke lands one block behind the face
```

#### 5.3 Сценарий 2: «Paint in air next to blocks»

```mermaid
sequenceDiagram
    participant T as "PainterTool / NoisePainter / GradientPainter"
    participant MM as "Axiom MaskManager"
    participant M3 as "MaskManagerMixin"
    participant PO as "PlacementOptions"
    participant ALM as "AirLayerMask"
    participant L as "ClientLevel"

    T->>MM: createSolidDestMask() at stroke start
    MM->>M3: @Inject HEAD
    M3->>PO: isAirLayerEnabled(activeTool()), getThickness()
    alt "air layer on"
        M3->>MM: getDestMask() (user mask)
        M3->>ALM: new AirLayerMask(userMask, thickness 1..6, level)
        ALM-->>M3: mask element
        M3-->>MM: cir.setReturnValue(airLayerMask)
        MM-->>T: stroke may touch non-collision blocks
        Note over ALM,L: test(xyz): no collision + passes user mask<br/>+ collision block within thickness (probe via MaskContext)
    else "air layer off"
        M3-->>MM: default solid mask (no injection)
    end
```

#### 5.4 Сценарий 3: «Block pipette»

```mermaid
sequenceDiagram
    participant U as "User in Select Block dialog"
    participant M4 as "SelectBlockWidgetMixin"
    participant E as "Eyedropper"
    participant UA as "UserActionMixin"
    participant W as "WorldRenderHookMixin"
    participant SBW as "Axiom SelectBlockWidget"

    U->>M4: clicks "Pick from world (pipette)"
    M4->>E: start(widget, id); closeCurrentPopup()
    loop "while picking"
        M4->>E: deliver(widget, id) on every row render
        UA->>E: LMB/RMB → pick(); Esc → cancel()
        W->>E: render(rc) → outline under cursor
    end
    E->>E: raycast via Tool.raycastBlock (no offset)
    E->>E: level.getBlockState(hit) → ServerCustomBlocks.getCustomOrVanillaStateFor
    alt "clicked a block"
        E-->>E: store result + target widget/id
        E->>SBW: reflection: resultState = picked CustomBlockState
        E->>E: cancel()
    else "clicked the sky"
        E->>E: keep picking
    end
```

---

### 6. Аудит рисков и техдолга под 26.3

| # | Риск | Место (файл:строки) | Суть |
|---|---|---|---|
| 1 | **Хрупкие миксины во внутренности Axiom** (не ванилла) | `RayCasterMixin.java:14` (полная сигнатура метода в строке), `ToolOptionsWindowMixin.java:30–34` (инжект AFTER чужого `Tool.displayImguiOptions()`), `SelectBlockWidgetMixin.java:15,25–29` (`FIELD`-инжект на `extraRender` **ordinal 0**), `MaskManagerMixin.java:21`, `UserActionMixin.java:13`, `WorldRenderHookMixin.java:14` | Любое переименование/сигнатурное изменение в Axiom 6.2 молча отключит фичи (из-за `required:false` в mixins.json:2) либо, при частичном применении, сломает поток UI. Ординал-инжект особенно хрупок: вставка/удаление любого другого обращения к `extraRender` в Axiom сместит точку инъекции. |
| 2 | **Рефлексия в приватные поля Axiom** | `Eyedropper.java:75–79` (`resultState`), `GlobalPresets.java:392–398` (`EditorUI.activeBlockHistory`, static), `GlobalPresets.java:400–410` (`ToolMaskWindow.switchMaskTab`, static) | Три недокументированных контракта без accessor-миксинов и без accessWidener. Переименование поля → «тихий» отказ функции (warn в лог), у `activeBlockHistory` — порча `apply()` пресета. Техдолг: заменить на `@Accessor`-миксины или AW. |
| 3 | **Пин к версии Axiom** | `stonecutter.properties.toml` (`deps.axiom = ">=6.1.5 <6.3"`) | Сознательная блокировка на 6.1.x – 6.2.x; Modrinth-зависимость `requires("axiom")` не ограничивает версию (publish/build.gradle.kts) — сторовая проверка слабее jar'овской. |
| 4 | **Клиентские импорты в `src/main`** | `MaskManagerMixin.java:8` (`net.minecraft.client.Minecraft`), `Eyedropper.java:10,58`, `GlobalPresetsUI.java` (весь ImGui) | Нет сплит-окружения (`splitEnvironmentSourceSets`), один source set. Безопасно только пока `"environment": "client"` в генерируемом fabric.mod.json (build.sh:73); при смене окружения — мгновенный краш dedicated server. |
| 5 | **Использование чужих i18n-ключей** | `ToolOptionsWindowMixin.java:50,54` (`axiom.tool.shape.placement_options`, `axiom.tool.shape.offset_when_placing`) | Переиспользование ключей Axiom: их переименование в Axiom оставит «сырые» ключи в UI. Остальные строки — хардкод на английском без собственного `lang`-файла (нет `assets/axiom_utilities/lang/`). |
| 6 | **Статический file-I/O при class-load и несинхронизированный `save()` относительно пресетов** | `PlacementOptions.java:42–44` (static `load()`), `PlacementOptions.java:173–183` (`synchronized save()` — ок), `GlobalPresets.java:150–171` (`reload()` не синхронизирован) | `ConcurrentHashMap`-карты потокобезопасны, но `GlobalPresets.presets` — не-volatile статический кэш без синхронизации; чтение из render-потока + потенциальный reload из другого потока может дать гонку. На практике всё живёт в render-потоке ImGui — риск низкий. |
| 7 | **Расхождение уровней байткода** | `axiom_utilities.mixins.json:5` (`compatibilityLevel: JAVA_17`) vs `build.sh:57` (`--release 25`) | Компиляция под Java 25 при декларации JAVA_17 в миксинах. Mixin 0.17.5 обычно допускает более высокий уровень, но [неочевидно] в будущих версиях это может дать предупреждение/отказ. |
| 8 | **`entrypoints` отсутствуют — инициализация неявная** | `build.sh:61–82` (генерация fabric.mod.json), `PlacementOptions.java:42–44` | Конфиг читается только при первом обращении к `PlacementOptions` из миксина. Если все миксины не применились (нет Axiom / сломались цели), конфиг и миграция старых файлов не выполнятся вовсе. Явный `ModInitializer` (даже пустой) сделал бы это детерминированным. |
| 9 | **Отсутствие `suggests` и рантайм-проверок `isModLoaded`** | `build.sh:75–80`, весь пакет `mixin/` | Единственная защита — `depends` + `required:false` + try/catch. Нет ни одного `FabricLoader.getInstance().isModLoaded(...)`. Допустимо, т.к. Axiom обязателен, но усложняет диагностику: отказы «тихие» (warn). |
| 10 | **Deprecated/удалённые API Fabric 26.3** | — | **Не обнаружены**: в исходниках нет ни `FuelRegistry`, ни `CompostingChanceRegistry`, ни `FabricPotionBrewingBuilder`, ни `StrippableBlockRegistry`, ни старых кодеков блоков — мод не использует Fabric API вообще (grep по импортам даёт только `net.fabricmc.loader.api.FabricLoader` в `AxiomUtilities.java:6`). Техдолг в этой категории пуст. |
| 11 | **Отсутствие локализации и собственных ресурсов UI** | `ToolOptionsWindowMixin.java:57,62–65`, `GlobalPresetsUI.java` (все строки) | Весь новый текст зашит в код на английском; нет `assets/axiom_utilities/lang/*.json`. |
| 12 | **Сборка зависит от внешнего окружения** | `build.sh:22–45` | Classpath строится из библиотек установленного Prism Launcher; воспроизводимость сборки зависит от машины. Нет CI-конфигов и Gradle-сборки самого мода. [неочевидно] это может быть осознанный выбор, но для новых агентов это главный «сюрприз» репозитория. |

---

*Конец документа. Источники: все 9 `.java`, `axiom_utilities.mixins.json`, `build.sh`, `mod.properties`, `README.md`, `CHANGELOG.md`, `publish/*.gradle.kts`, `publish/gradle-wrapper.properties` — прочитаны целиком; `git status` перед записью был чист.*
