# 标签复刻机 label-reprint-android

**当前版本：V2.8（2026-11-26）** — 去掉「连上打印机后每 5s 一次状态轮询」，详见 `docs/V2.8-版本记录.md`。

近期版本（完整清单与安装包指纹见 `docs/修改记录.md`）：

| 版本 | 主题 |
|---|---|
| **V2.8** | 状态查询改按需（连接后一次 / 手动刷新 / 打印失败），连上后不再有周期性蓝牙流量；连续失败即停用自动查询 |
| **V2.7** | 按官方 Link-OS 2.14 文档重做连接/打印/状态：打印路径**不发**状态命令、状态走独立 `BluetoothStatusConnection`、查询用 `PrinterUtil.getCurrentStatus(…, ZPL)` |
| **V2.6** | 修 ZR668 的 NPE —— Link-OS 的 JSON 状态键在部分固件为 null，SDK 不判空就 `replaceAll` |
| **V2.5** | 打印分辨率 203/300/600 dpi 支持（所有点常量改 mm 声明，按 dpi 折算） |
| **V2.4** | 文字 OCR 升级 PP-OCRv6 small（18708 字统一字典） |

框架与几何基线见 `docs/V2.0-版本记录.md`；V2.1~V2.3 见各自记录（四点标定 / Hough 框线 / 字号与 `^BY` 缩放）。
逐版改动、安装包体积/sha256/签名指纹都在 `docs/修改记录.md`。
封版回归 `python tools/regress.py`（常量自检 18 项；ZPL 3 处 FAIL 为既有基线，不是回归失败）。


**当前正式安装包**：`out/label-reprint-V2.8-release.apk`（`versionName=2.8` / `versionCode=28`，
469,017,594 B，sha256 `ffdce22a50c37e17a3b9e0f7e223694e24603448cae124abff399eedd3a8beda`，
模型全部内嵌、无需联网）。`out/*.apk` 不入库，装机包在本地；从 V1.3 起同一把正式密钥签名，
可 `adb install -r` 覆盖升级。
⚠️ **AI Data Capture SDK 必须用 4.0.6**：4.1.0 在 TC201（QCS6690 / Android 15）上初始化直接抛
`AI Vision SDK is not supported`（Zebra 自家 App 同样崩），4.0.6 不限机型。条码模型 `barcode-decoder-5.0.4` 不变。
签名密钥 `android-app/release.keystore` + `keystore.properties` 必须与源码一起备份，丢了就无法原地升级；
**密钥与厂商 SDK 二进制不入本仓库**（`libs/*.aar|*.jar`、`release.keystore`、`keystore.properties` 已被 `.gitignore` 排除），
clone 后需自备这三样才能出包：SDK 从 JFrog `zebratech.jfrog.io` 或 `D:\AISuite_Android_Samples\models` 取，
签名文件从本地离线备份取（本机仍在原位）。`testImage/` 的 6 张现场照片同理只留本地。
V1.3 之前的包是 debug 签名，**从旧版覆盖安装会失败，需先 `adb uninstall`**；V1.3 → V1.4 可直接 `install -r`。

拍照 ↓ 识别 ↓ 重新生成 ZPL ↓ 打印。目标是「看到一张标签，把它重新打出来」。

```
照片 ──► 标定基准(label/full) ──► 条码识别 ──┐
                                    文字 OCR ──┴─► 元素表 ──► 版面映射 ──► ZPL ──► 打印/导出
```

## 条码识别引擎（调研结论）

| 方案 | 性质 | 结论 |
|---|---|---|
| Zebra AI Data Capture SDK `barcode-decoder` 5.0.4 | 真·DL（检测+解码一体，旋转框） | **首选**。已在本机 `D:\AISuite_Android_Samples\models` 与 `~/.m2`；官方免费永久授权；仅限 Zebra TC53/58/73/78、ET60/65、EM45、MC9400/9450（Android 14+） |
| zxing-cpp `io.github.zxing-cpp:android:3.1.1` | 传统算法（C++/JNI，抗畸变） | **兜底**。Maven Central 可达；无 GMS 依赖，任何安卓机可用 |
| ML Kit Barcode | 依赖 Google Play Services | 企业机常无 GMS，不作主通道 |
| Scandit / Scanbot | 商业授权 | 不采用 |

**LLM 路线不通**：多模态大模型读不出 Code128 的条宽序列，必须「专用检测 + 解码」。

## 目录

```
tools/             PC 端 Python 参考实现（一切算法的基线，Kotlin 逐条对齐它）
  zpl_geometry.py  标签尺寸/字号度量/锚点偏移/码制容量 —— 唯一真源，Kotlin 必须 1:1 镜像
  label_frame.py   照片像素→标签点阵的「基准」：label(找标签四边形并矫正) / full / content
  label_to_zpl.py  主链：解码 → OCR → 元素表 → 映射 → ZPL
  ppocr_ref.py     PP-OCR det/rec 后处理（PPOCR_MODEL=v6|v4，与安卓端同一批模型）
  validate_zpl.py  机器校验：^XA/^XZ、^FD/^FS、^PW/^LL、坐标越界、条码估算宽度、禁用指令
  render_check.py  用 Labelary 渲染生成结果，做「原图 vs 重打」并排对照
  fidelity.py      定量评估：墨迹 IoU + 逐行带位置偏差（点）
  calib_text.py    用真实渲染端标定 ^A0/^A@ 字宽字高
  regress.py       封版回归：demo + 逐个成品 ZPL 校验 + 关键常量自检，一条命令出结论
  demo.py          一键跑全程
samples/ out/ shots/ docs/
android-app/       (第 2 步) Kotlin + Compose
```

## 已实测钉死的结论

1. **`^FT` 锚点 = 要素的下边缘**，不是左上角。字高 20/40/80/120 点时渲染实测字高 = 0.775×字号，
   而把锚点放在 y=20 时大于 20 点的字全部被裁掉 —— 这就是锚点语义的直接证据。
2. **字号必须同时受宽高约束**。只按高度推字号，`NANJING` 会超出 `^FB` 可用宽度并**被静默截断**
   （第一次实测就出现 "NANJIN"+折行）。`font_size_for()` 取 `min(高推出, 宽推出)`。
3. **映射基准不能是「要素包围盒铺满」**（`content`）：实测逐行带位置偏差 30~129 点 = 4~16mm；
   `full`（照片本身就是裁到标签边缘的）偏差 0~12 点。两者 IoU 0.16 vs 0.41~0.56。
   → 所以 A 必须支持「找标签四边形矫正」；`content` 只能当显式选项，且在 UI 上要提示会改绝对尺寸。
4. **基准已是整张标签时，映射不能再加自己的边距**：加了 `MARGIN/TOP_OFFSET` 会整体偏移 16~22 点。
5. **条码下方的人眼可读串（HRI）不能既当条码又当文字打两遍**：内容与条码一致、位于条码正下方且横向重叠
   → 归并成 `^BC...,Y`（`elements[].hri = true`），并从文字元素里删除。
6. **纸面尺寸＝模板唯一真源**：`zpl_geometry.TEMPLATES`（模板1 60×40 = 480×320、模板2 70×70 = 559×559、
   模板3 70×100 = 559×799，203dpi；模板3 是**纵向**标签）。
   两端都从这里推 `^PW/^LL/^FB/布局`，不许在别处写尺寸字面量。
7. 取整用 `round_half`（半进上），Python 的 `round()` 是银行家舍入，在 .5 边界会和 Kotlin `Math.round` 差 1 点。
8. **`^BY` 模块宽下限 2 点**（1 点 = 0.125mm 在 203dpi 下印糊；ISO 对 Code128 要求 X ≥ 0.19mm）。
   印糊的后果不是读不出，而是**扫描器按条宽反推码制，把 Code128 判成 Code39** —— 用户报的就是这个。
   纯数字内容按 **Code128C** 算模块数（`(n+1)/2` 个符号，20 位 = 145 模块而不是 255），否则会误判"放不下"。
9. **汉字（`^A@` + SimSun）占 1.0 em 宽、字高 ≈ 字号本身**；ASCII 才是 0.51 em / 0.775 字高比。
   两个比值混用 → 中文字号偏大 → 超 `^FB` 字段宽时**打印机不是截断，而是把字符挤着叠印**
   （用户报的"文字重合"）。另加硬兜底：字号减到实测宽度装得进字段为止。
10. **基准取"标签"而不是"照片"**：照带背景时按整幅映射会让内容整体缩一半，且模块宽会算成 1 点。
    `label_frame.detect_label_quad` 检出的候选面积 ≥92% 画面时要判为背景（深色桌面是更大的连通域）。
11. **条码的"元素框底"不是"印出来的底"**：`^FT` 对二维码锚的是**符号（含 4 模块 quiet zone）的下缘**
    （`y = 框顶 + 黑模块高 + 4×mag`），实测比照片里量的墨迹底低 **28 点（3.5mm）**。净空/避让必须按
    `printedBottom()` 算，按框底算永远差一截 → 文字压进 QR 的 quiet zone，扫不出来。
    另：净空判据必须是"整行都在条码上方才跳过"，否则"文字已经压在条码里"这个最该修的 case 会被静默跳过。
12. **BLE 打印需要新 ZSDK jar**：2018 版 `ZSDK_ANDROID_API.jar` 里只有 `com.zebra.sdk.comm.*`（经典 SPP），
    没有 `com.zebra.sdk.btleComm.*`，所以"加 BLE 支持"第一步是换 jar（旧包留 `.bak`）。
    另：`BluetoothLeDiscoverer` 按 Zebra 的服务 UUID 过滤，**固件没广播那串 UUID 的机器永远扫不到** ——
    必须再开一路原生 `BluetoothLeScanner` 才能回答"打印机在不在广播"。
13. **BLE 打印机不在系统配对表里**：`BT:` 与 `BLE:` 是两条链路，`BLE:` 不需要系统配对、直接建 GATT；
    也不能用"经典连不上就回退 BLE"来兜底（会掩盖真错误）。目标串（含前缀）必须落盘，否则每次开机都要重扫。

## 用法

```bash
PY=/c/Users/shenyf/AppData/Local/Programs/Python/Python314/python.exe
$PY tools/label_to_zpl.py samples/label_sample_1.png --template 1 --frame full
$PY tools/validate_zpl.py "out/*.zpl" --template 1
$PY tools/render_check.py out/label_sample_1.zpl samples/label_sample_1.png --template 1
$PY tools/fidelity.py out/label_sample_1.zpl samples/label_sample_1.png --template 1
$PY tools/demo.py --template 1 --frame full
```

`--frame`：`label`（照片里有标签，自动找四边形矫正）/ `full`（已裁到标签边）/ `content`（按内容铺满）/ `auto`。

## 进度（V1.3 已封版 / tag `v1.3`；当前 V2.8）

- [x] Android 工程：CameraX 拍照/选图 → 引擎 → 可编辑元素列表 → 照片上叠框 → ZPL 预览/复制/导出
- [x] `BarcodeEngine` 双实现 + `HybridBarcodeEngine`（二维码走 DL、一维码走 zxing）
- [x] 文字 OCR：PP-OCRv6 small（ORT + OpenCV）在端侧跑通（V2.4 从 v4 升级，18708 字字典）
- [x] 透视校正：`label_frame.detect_label_quad` 的 Kotlin 版（`LabelFrame.kt`，候选面积 ≥92% 判背景）
- [x] 打印：Zebra Link-OS 蓝牙直出（secure→insecure 降级），真机 TC73 → ZR668 实测通
- [x] 两端逐字节比对回归（`tools/device_zpl_check.py`，条码-only 3/3；OCR 链路 ±2 点）
- [x] 真机实拍（TC73，12MP）+ 用户实拍药品追溯码标签 → 打印，几何对齐通过
- [x] V1.0 之后：拍摄取景指示框（长宽比随模板）、模板3 改为 70×100 纵向标签
- [x] V1.1：预览画幅与拍照对齐（原先预览被 `FILL_CENTER` 裁边，只见约 54% 横向视野）
- [x] V1.1：**取景框有语义** —— 没检出标签边框时按框取内容，框外要素丢弃（`label/CaptureFrame.kt`）
- [x] V1.1：每次拍照自动备份原图到 `/sdcard/Android/data/com.tiaomabang.labelreprint/files/shots/`（JPEG q92）
- [x] V1.2：界面配色对齐 zebra.com（黑底 + `#A8F931` 荧光绿强调）
- [x] V1.2：**二维码与其下方要素净空 = 通用 6 点 + 1mm = 14 点**；净空改按"实印下缘"算（`^BQ` 的
      `^FT` 锚点含 4 模块 quiet zone，框底会比实印下缘高 20~60 点），并修掉"文字压在条码里反被跳过"的漏判
- [x] V1.3：**打印机状态卡片** —— 灯色四档（未连接/连接中/已连接/失败）、型号+地址、实时状态
      每 5s 自动刷新（`status()` 与打印共用一把锁，避免读写交错）、设备 chip 高亮选中、刷新/重连按钮
      —— **该 5s 轮询已在 V2.8 移除**：连上后不再有周期流量，状态改为按需查询（见 `docs/V2.8-版本记录.md`）
- [x] V1.3：正式密钥签名的完整安装包（模型 153MB 条码 + 16MB OCR 全部内嵌，`keystore.properties` 定签名）
- [x] V1.4：应用启动图标（`tools/make_launcher_icon.py` 从 `design/icon_source.png` 生成自适应图标）
- [x] V1.5：图标构图修正（裁剪按 `alpha≥32` 掩膜、主体 84dp、四边留白对称）
- [x] V1.6：打印机连接独立成页 + 低功耗蓝牙（BLE）；ZSDK jar 换含 `btleComm` 的新版
- [x] V2.0~V2.3：框线成一等公民（`^GB`）、EAN-13 发 `^BE`、四点标定可点按放角点、框线识别改 Hough
      （14 张现场照片 11 张精确 4 横 2 竖，≈500ms）、要素编辑支持字号与 `^BY n,m` 缩放
- [x] V2.4：文字 OCR 升级 PP-OCRv6 small（词典 6625 → 18708 字，EAN-13 人眼可读串不再丢位）
- [x] V2.5：打印分辨率 203/300/600 dpi（点常量 mm 化，203dpi 输出逐字节不变）
- [x] V2.6：修 ZR668 状态查询 NPE（SDK 不判空）
- [x] V2.7：按官方 Link-OS 2.14 文档重做——打印路径不发状态命令、状态通道独立、查询走官方入口
- [x] V2.8：移除 5s 状态轮询（连上后静默），状态按需查询 + 连续失败停用
- [x] 新增 `zpl/SpecCompiler.kt`：spec 方言（模型只出毫米 JSON → 设备端确定性生成 ZPL），
      与 Python 参考实现逐字节比对（`./gradlew :app:testDebugUnitTest`，4 tests / 0 failures）；
      **尚未接入 UI 与打印路径**
- [ ] 打后自动拍照比对验收、APK 体积（434 MiB → 裁掉 19MB 自检样图 / 评估 SNPE 库）

## 条码引擎：实测短板与混合策略

| 引擎 | 强项 | 短板（实测） |
|---|---|---|
| Zebra DL `barcode-decoder-5.0.4` | 二维码稳、给真包围盒/四角 | 一维码在 <~4px/模块 时解不出（检测到、value 空） |
| zxing-cpp 3.1.1（`tryHarder=true`） | 一维码能解，并回完整符号框（与 PC 端逐点一致） | 糊图上的二维码不如 DL 稳 |

`HybridBarcodeEngine`：zxing 先入、DL 后入，同一物理符号（文本 + IoU>0.3）只在"新框大 10% 以上"时被顶替
——这样端侧与 PC 参考实现（用的就是 zxing）保持逐字节可比。DL 还有预算闸（单张 25s；原图 >4MP 或
候选区域 >1MP 就跳过"放大重扫"），否则真机 12MP 照片上会一直空转。
