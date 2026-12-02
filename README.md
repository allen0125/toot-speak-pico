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

在线教练通过 OpenAI Realtime API 收发 24 kHz 单声道 PCM。模型接收学习者的实际声音，点评时可示范语法、连读、弱读、爆破音和自然转述。真实口音和头显采音会影响纠错质量。[OpenAI 实时语音会话](https://developers.openai.com/api/docs/guides/realtime-conversations)

在头显输入有 Realtime 访问权限的个人 API 凭据，并允许使用麦克风。凭据只存在本次进程内，可在「更换语音凭据」中清除。在线练习会向 OpenAI 发送当前课文、上一轮点评和本轮麦克风音频，费用计入对应 API 项目。本机自练的录音保存在应用私有目录。向多用户提供统一账户时，可以在服务端签发临时凭据。[Realtime 临时凭据](https://developers.openai.com/api/reference/resources/realtime/subresources/client_secrets/methods/create)

客户端使用服务端语音活动检测，自己控制教练何时开口。停顿后以独立的文本响应静默评估是否已经讲完、需要提示或应该等待。学习者继续说话会使旧判断失效。教练讲话期间暂停上传麦克风，等扬声器播放完毕再轮到学习者。[语音活动检测](https://developers.openai.com/api/docs/guides/realtime-vad)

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

单元测试读取原始课程包，检查五句时间轴、听写结果、讲解与转述线索。轮次测试覆盖自然停顿、过期提示、主动结束和递减提示。真机验收需要走完一轮背诵和转述，包括停顿后续说、故意改变关键事实、听完点评后进入下一轮，以及切到后台时停止录音。原生界面布局、麦克风回声和模型的纠错质量需要在目标运行环境中确认。

课程格式、示例课和部分 Kotlin 代码来自 Toot Speak，沿用 MIT 许可。示例音频由原项目使用 CMU Flite 的 SLT 音色合成。[原版示例课说明](https://github.com/allen0125/toot-speak/tree/main/examples)
