import { router } from '@kit.ArkUI'

@Entry
@Component
struct Index {
  aboutToAppear() {
    // Auto-navigate to test page after a short delay to let UI settle
    setTimeout((): void => {
      router.pushUrl({ url: 'pages/TestPage' })
    }, 500)
  }

  build() {
    Column() {
      Text("Compose In-App Test")
        .fontSize(24)
        .margin({ bottom: 20 })

      Button("Run Tests")
        .onClick(() => {
          router.pushUrl({ url: 'pages/TestPage' })
        })
        .width('80%')
        .height(80)
        .fontSize(20)
    }
    .width('100%')
    .height('100%')
    .justifyContent(FlexAlign.Center)
    .alignItems(HorizontalAlign.Center)
  }
}
