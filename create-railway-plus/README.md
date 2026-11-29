# 机械动力：铁路增强（Create: Railway Plus，CRP）

NeoForge 1.21.1 附属模组，mod id `railway_plus`，工程名 `CreateRailwayPlus`；售票机、两类闸机、票卡与车载显示方块均为本模组自带注册。

- Create / CRN / Simurail 仅保留可选兼容探测，未安装时模组仍可启动。
- 身份证、报销凭证、车票、`/railway` 命令、售票机 MCEF 网页、闸机规则、车站扫描与后台同步、内置调度台均在本模组内实现。
- 完整安装、玩家流程、设备命令、后台配置与排错见上一级 [README.md](../README.md)；设备流程与工程结构补充见 [README-铁路票务附属.md](../README-铁路票务附属.md)；后端接口口径见 [API.md](../API.md)。

## 构建

```powershell
.\gradlew.bat build                          # 完整打包，自动递增版本号
.\gradlew.bat compileJava -PnoVersionBump     # 仅校验编译，不递增版本
```

产物位于 `build/libs/`，仅主 Jar 放入 mods，`-sources.jar` 不放入。
