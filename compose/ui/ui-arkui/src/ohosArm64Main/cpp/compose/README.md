# Compose Multiplatform for OHOS

## 安装

```bash
ohpm i @cpf-kmp-cmp/compose
```

## 配置

### 添加依赖

在模块的 `oh-package.json5` 中添加：

```json5
{
  "dependencies": {
    "@cpf-kmp-cmp/compose": "^1.9.2-0.3.0"
  }
}
```

### 初始化资源管理器

在 `EntryAbility.onCreate` 中初始化资源管理器，确保 Compose 能访问应用资源：

```typescript
import { initResourceManager } from 'libentry.so';

export default class EntryAbility extends UIAbility {
  onCreate(want: Want, launchParam: AbilityConstant.LaunchParam): void {
    initResourceManager(this.context.resourceManager);
  }
}
```

## 使用

### 基本用法

1. 导入 `Compose` 组件和控制器：

```typescript
import { Compose } from '@cpf-kmp-cmp/compose';
import { MainArkUIViewController } from 'libentry.so';
```

2. 创建控制器并使用 `Compose` 组件：

```typescript
@Entry
@Component
struct Index {
  private controller = MainArkUIViewController();

  build() {
    Stack() {
      Compose({
        controller: this.controller,
        libraryName: "entry",
        onBackPressed: () => false
      }).width('100%').height('100%')
    }
  }

  onPageShow() {
    this.controller.onPageShow()
  }

  onPageHide() {
    this.controller.onPageHide()
  }

  onBackPress(): boolean | void {
    return this.controller.onBackPress()
  }
}
```

更多详细使用指导请移步 [官方文档](https://gitcode.com/CPF-KMP-CMP/docs.git) 或 [示例项目](https://gitcode.com/CPF-KMP-CMP/kmp-cmp-test-demo.git)。

## 系统要求

- OpenHarmony API 17+
- DevEco Studio 5.0.5+

## 许可证

Apache License 2.0
