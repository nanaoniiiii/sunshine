# 本机管理接口

管理 REST API 监听 `127.0.0.1:47990`，由 Android 应用和已授权的 ADB 管道访问。应用内客户端自动使用当前服务实例的内部凭证。接口拒绝缺失或错误的 Bearer 凭证；拒绝请求时关闭连接，避免尚未读取的 POST 请求体干扰后续请求。

凭证在每个服务实例启动时随机生成，仅保存在进程中，停服后撤销。旧实例的退出不会撤销新实例的凭证。应用客户端限定回环地址，关闭重定向，服务尚未就绪时结束本次请求。

原生 GameStream 的设备发现、配对和串流仍由原生协议服务处理。这里的凭证用于管理 REST API。

## 诊断工具

工具可以使用 `tools/host_api.py` 自动建立指向指定 ADB 设备的临时转发，获取管理凭证并处理服务重启后的凭证刷新：

```python
from host_api import HostApi

with HostApi("adb", "<SERIAL>") as host:
    status = host.request("service-startup")
    diagnostics = host.request("diagnostics")
```

指定设备的方式也保证 API 采样与 ADB 显示、功耗采样来自同一台主机。工具保留对旧版无凭证 API 的兼容，不输出管理凭证。

授权的 Android 服务诊断通过 `dumpsys activity service com.alkaidlab.sunshine/.service.SunshineService --admin-token` 显式获取当前凭证；Android ActivityManager 检查调用方的 DUMP 权限。普通服务诊断不包含凭证。调用 API 使用 `Authorization: Bearer <本机管理凭证>`。

`tools/validate_device_display.py`、`tools/headless-dex/validate_runtime.py` 和 `tools/diagnose_virtual_stream.py` 已使用该通道。后两项保留旧的 `--host` 参数；提供 ADB 和序列号时，通过所选设备的回环通道管理。

可用纯管理验证检查实际应用客户端、未授权请求和局域网监听边界，测试后覆盖恢复指定的正常安装包：

```text
python tools/validate_device_display.py --serial <SERIAL> --restore-apk <RELEASE_APK> --operation management --output work/management-validation
```
