## R0 基线核对

master 630b08ff0，主规范 §1.2 各行状态沿用。PluginManager.installPlugin 注册 BridgeDesignerPlugin。build.gradle 提供 test、build、runServerSmoke、runGameTest、benchmarkTest。无 AGENTS.md。旧工程与直线几何保留，曲线与其他桥型、道路协作尚不可用。挖方仅供预览，施工冻结。

| 阶段 | 状态 | 生产代码 | 既有断言文件 SHA256 |
|---|---|---|---|
| 0 | IMPLEMENTED | [BridgeProject](../../src/main/java/com/plot/plugin/bridge/BridgeProject.java) | [BridgeChecks.java](../../src/test/java/com/plot/plugin/bridge/BridgeChecks.java) 513809E5A585144B5277B2B42B57496FB12705CEA97F9C4CFD30FAF06C4644A7 |
| 1.1 | IMPLEMENTED | [SlabPlanner](../../src/main/java/com/plot/plugin/bridge/SlabPlanner.java) | [SlabChecks.java](../../src/test/java/com/plot/plugin/bridge/SlabChecks.java) 100E6CA10EFCC136308F0D634428CA42753609062CCAC04A9D5429AA4C598489 |
| 1.1.2 | IMPLEMENTED | [BridgeBuild](../../src/main/java/com/plot/plugin/bridge/BridgeBuild.java) | [HistoryChecks.java](../../src/test/java/com/plot/plugin/bridge/HistoryChecks.java) 8D9B4DE0B190587251E567A2D8A85BB85C4896ED503ADE5C2404EBE494C9B8CF |
| 1.2A | IMPLEMENTED | [BridgePlanner](../../src/main/java/com/plot/plugin/bridge/BridgePlanner.java) | [GirderChecks.java](../../src/test/java/com/plot/plugin/bridge/GirderChecks.java) FEAAE49450EBD099D353CAB91985F1F8A9A96110F7C162F3627AF2103431A2FD |
| 1.2B | IMPLEMENTED | [BridgeSupports](../../src/main/java/com/plot/plugin/bridge/BridgeSupports.java) | [PierChecks.java](../../src/test/java/com/plot/plugin/bridge/PierChecks.java) 915618A5652D847BBC9DC72DBAA201299109BA3C4EBC8AF919F5FC2A8DBF0765 |
| 1.2B | IMPLEMENTED | [BridgeSupports](../../src/main/java/com/plot/plugin/bridge/BridgeSupports.java) | [WaterPierChecks.java](../../src/test/java/com/plot/plugin/bridge/WaterPierChecks.java) B117980C8433BD82C93DC716B569A108E9C2174FD1CC55895908E81C0C54F587 |
| 1.3A.1 | IMPLEMENTED | [BridgeAbutments](../../src/main/java/com/plot/plugin/bridge/BridgeAbutments.java) | [AbutmentChecks.java](../../src/test/java/com/plot/plugin/bridge/AbutmentChecks.java) 0F151A6045F8EBA8FFB69E1909F4958F3759AA3A057F485571B66FD07FFCEC83 |
| 1.3A.2 | IMPLEMENTED | [BridgeAbutments](../../src/main/java/com/plot/plugin/bridge/BridgeAbutments.java) | [WingSteppedChecks.java](../../src/test/java/com/plot/plugin/bridge/WingSteppedChecks.java) 48A6825A7649D720C0553BB13DE3D5941BF36D9760918D2414C0CFC6D4BF7CCE |
| 1.3A.3 | IMPLEMENTED | [BridgeApproachPlanner](../../src/main/java/com/plot/plugin/bridge/BridgeApproachPlanner.java) | [ApproachChecks.java](../../src/test/java/com/plot/plugin/bridge/ApproachChecks.java) 81554F8E2E00E25642D72ABE269FAD8CA2EA25B38CD02158A4969A17186EB861 |
