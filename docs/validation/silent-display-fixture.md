# 纯视频显示实机夹具

`tools/validate_device_display.py` 使用临时 `validation` 变体，在已授权的真机上检查显示服务连接、虚拟屏输出和释放。该变体继承 Release 的混淆、资源收缩和签名配置，额外编入 `src/debug` 中的显式测试入口。正常 Release 包只编入发布代码。

准备一份同签名、同版本的 Release APK，作为测试后恢复使用的安装包。手机需已允许这台电脑 USB 调试，授权管理器的后台服务已运行，Sunshine 已获得相应授权。工具会确认没有活动串流和已有虚拟屏，再开始测试。

```text
python tools/validate_device_display.py --serial <ADB_SERIAL> --restore-apk <RELEASE_APK> --output work/device-display-validation
```

可重复提供 `--serial` 按顺序运行多台设备；`--unminified` 选择 Debug 变体，`--skip-build` 使用已经构建的对应变体。开发变体沿用恢复包的包名、版本号、版本名和签名，覆盖安装保留应用数据与授权。测试完成后工具覆盖恢复指定的 Release 包并检查原显示设置。

运行过程：

1. 两个并发调用连接显示服务，确认取得同一个经过校验的 Binder。
2. 创建 1280×720 临时虚拟屏，把输出接到 `ImageReader`。
3. 在该显示上启动测试专用的静音动态图样，核对 Activity 的显示 ID、真实图像帧及画面变化。
4. 释放显示服务、图像和回调线程，检查显示数量与 Android 默认桌面设置恢复。
5. 恢复正常应用包、主机就绪状态以及尺寸、密度、旋转和默认桌面设置，检查音频仍处于空闲。

测试入口使用 Android 自身的 Instrumentation，只有显式传入 `permitDisplay=true` 才执行。工具保存分阶段状态、历史进程退出原因、完整错误、像素统计和恢复结果，便于区分前置授权、绑定、系统显示创建、画面和清理问题。

这条路径检查本机特权服务和实际显示像素。网络串流、编码/接收端、触摸与实体手柄分别验收。夹具不创建音频会话，不播放声音；临时验证包不作为发布安装包上传。
