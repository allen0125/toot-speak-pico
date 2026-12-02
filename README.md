# Toot Speak 空间练习室

在 PICO Space Pro 的共享空间里打开一堂英语课。右侧讲义承载课文与练习，左侧的机器人啾啾负责倾听、示范和点评。可以注视机器人并捏合与它互动，也可以使用悬浮工具栏切换阶段。工程采用 Kotlin、PICO Spatial SDK 6.3.4、原生 SpatialUI 和 ECS 实体。

## 练一堂课

首次启动会载入原版示例课 *A Rainy Morning*。通过「课程」导入 iOS 或 Android 版导出的 `.tootpack`。重新导入相同课程 ID 会更新材料，保留训练进度。

1. **盲听**。读引导问题，听完整篇。
2. **听写**。逐句听原音，输入英文并核对词语和漏听的弱读词。
3. **精析**。查看课程包提供的译文、结构、朗读提示和词搭。
4. **背诵**。选择「和啾啾练习」，听完开场后开始背。啾啾给你时间接下一句，明显卡顿时给一个词或下一层意思。讲到结尾或选择「我说完了」后进入点评。
5. **转述**。用自己的英文讲同一件事。啾啾可以在意群之间追问，先关注人物、事件和因果，再示范值得改进的表达或读音。

两种模式独立记录轮次和最近一次点评。第一轮显示多条线索，第二轮只保留一个起点，第三轮收起提词。背诵每轮主动提示的上限依次为 2、1、0；转述为 3、2、1、0。收起提示后仍有整轮点评。选择「本机自练」可以录音、回放并对照原音。

## 语音接入

在背诵或转述讲义中选择「切换语音服务或凭据」，可在 OpenAI 和豆包 Seed-Realtime 1.0 之间切换。应用记住服务选择，两家的凭据分别保留在进程内。更换服务时沿用这门课的练习轮次和上轮点评。

**豆包纯语音。** 选择豆包，输入已开通 Seed-Realtime 1.0 的火山引擎豆包语音 API Key，点击「连接并开始」。听到提示或看到「在听你说」后即可开口，讲完可直接说「我说完了」。头显以 16 kHz 采集、24 kHz 播放，摄像头和屏幕画面均不参与。豆包同时接收课文和上轮点评，并用语音回答。学员插话时，服务端的取消事件会清空旧播报。完整播完以「本轮点评」开头的总结后，应用保存点评。使用量计入对应火山引擎账号。[火山引擎 Seed-Realtime 接入说明](https://docs.volcengine.com/docs/doubao-voice/seedrealtime?lang=zh)

**OpenAI 背诵使用 Realtime。** 学员自然停顿后，应用会静默判断应该继续等、给一个小提示，还是开始点评。啾啾讲话时暂停上传麦克风，播放结束后恢复。背诵和转述都使用 24 kHz 单声道 PCM。[Realtime 语音活动检测](https://developers.openai.com/api/docs/guides/realtime-vad)

**OpenAI 转述使用 GPT-Live。** 啾啾说话期间，麦克风持续上传学员原声，学员可以直接插话或改口。讲义分别显示双方字幕。遇到需要提示的停顿，应用将课文和双方转写交给 `gpt-5-mini` 核对内容。等待结果期间学员说了新内容，旧判断就会失效。啾啾优先关注事实和顺序，再根据学员原声选择一个发音、连读、弱读或爆破音细节作示范。听辨不清时，教练应请学员再说一次。[Live WebSocket 协议](https://developers.openai.com/api/reference/resources/live/primary-websocket) · [Live 委托机制](https://developers.openai.com/api/docs/guides/live-delegation)

讲到结尾或选择「我说完了」可以进入点评。转述模式在收到会话结束确认且本机播完点评后保存本轮结果。连接中断后，可以从当前轮次重新开始。

**个人开发版使用自带密钥。** 在头显上允许麦克风权限，输入自己的 API 项目密钥。转述需要同一项目可访问 `gpt-live-1.1` 和 Responses 的 `gpt-5-mini`；只用于 Realtime 的临时凭据适用于背诵。凭据只保留在进程内，可在「切换语音服务或凭据」中清除。在线练习会发送课文、上一轮点评和麦克风音频。转述的内容核对请求还会发送双方转写，并设置 `store: false`。Live 按连接时长计费，内容核对另按模型用量计费，两者均计入个人项目。本机自练的录音保存在应用私有目录。若面向多用户发布，共用项目密钥应由自己的服务端保管。[OpenAI API 定价](https://developers.openai.com/api/docs/pricing) · [Live 连接与身份验证](https://developers.openai.com/api/reference/resources/live/primary-websocket)

## 构建和运行

使用 JDK 17 或 21、Android SDK Platform 36，以及可访问 Google Maven、Maven Central、Volcengine Maven 的构建环境。通过 Android Studio 配置 SDK 路径，或设置 `ANDROID_HOME`。目标设备或 PICO 模拟器需支持 Spatial SDK 6.3.4。

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
pico-cli device list
pico-cli app install app/build/outputs/apk/debug/app-debug.apk --replace --device "$DEVICE_ID"
pico-cli app launch com.allen0125.tootspeak.spatial --device "$DEVICE_ID"
```

将 `DEVICE_ID` 设为设备列表返回的目标 ID。

## 验证

单元测试覆盖原始课程包、背诵停顿与轮次、转述提示预算、双方字幕交错、自我纠正后的旧提示、内容核对响应解析，以及点评字幕和音频的结束条件。

以下场景用于 PICO Space Pro 真机验收。

| 场景 | 操作与观察 |
| --- | --- |
| 转述时改口 | 故意说错一个关键事实，在啾啾开口时说出正确版本。检查学员字幕是否收到了改口、点评是否采用了最终版本，并留意扬声器回声有没有混入学员字幕。 |
| 背诵时停顿 | 在句中停两三秒再继续，之后另起一轮并故意长时间卡住。比较啾啾在正常换气和明显卡顿时的反应。 |
| 原声反馈 | 分两轮说同一句话，一次自然连读，一次刻意逐词停顿。比较啾啾的反馈与实际录音；记录能听见的差异、漏判和误判。 |
| 保存与中断 | 完整听完一轮点评，检查下一轮轮号和上轮反馈。再在点评中退出练习，检查轮号与保存内容，并确认切到后台后麦克风停止。 |

课程格式、示例课和部分 Kotlin 代码来自 Toot Speak，沿用 MIT 许可。示例音频由原项目使用 CMU Flite 的 SLT 音色合成。[原版示例课说明](https://github.com/allen0125/toot-speak/tree/main/examples)
