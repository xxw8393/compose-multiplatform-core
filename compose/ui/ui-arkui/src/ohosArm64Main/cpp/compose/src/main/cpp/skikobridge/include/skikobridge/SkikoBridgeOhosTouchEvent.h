/*
 * Tencent is pleased to support the open source community by making ovCompose available.
 * Copyright (C) 2025 THL A29 Limited, a Tencent company. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

#ifndef SKIKOBRIDGE_MAIN_CPP_INCLUDE_SKIKOBRIDGE_SKIKOBRIDGEOHOSTOUCHEVENT_H_
#define SKIKOBRIDGE_MAIN_CPP_INCLUDE_SKIKOBRIDGE_SKIKOBRIDGEOHOSTOUCHEVENT_H_

#include "types.h"
#include "napi/native_api.h"

typedef napi_value SkikoBridgeJSTouchEvent;
typedef napi_value SkikoBridgeJSTouchObject;

#pragma mark - v2
/* Single touch event point object */
typedef struct SkikoBridgeNativeTouchObject {
    int touchType;
    int id;
    float x;
    float y;
} SkikoBridgeNativeTouchObject;

/* Single touch event history point object (touchObject embedded as value, POD without ownership pit) */
typedef struct SkikoBridgeNativeTouchHistoricalPoint {
    int size;
    float force;
    long timestamp;
    SkikoBridgeNativeTouchObject touchObject;
} SkikoBridgeNativeTouchHistoricalPoint;

/* Single Touch Event History Point Object */
typedef struct SkikoBridgeNativeTouchEvent {
    int id;
    int touchType;
    long timeStamp; // aligned to Android Compose

    int touchesCount;
    void *touchesObject;

    int historicalPointsCount;
    void *historicalPoints;

} SkikoBridgeNativeTouchEvent;

/*
Create a C TouchEvent from the JS touchEvent
*/
SKIKO_EXPORT SkikoBridgeNativeTouchEvent *
skikobridge_create_native_touch_event_from_jsevent(SkikoBridgeJSTouchEvent jsTouchEvent);

/*
Read the touchObject at index from the nativeTouchEvent array
*/
SKIKO_EXPORT SkikoBridgeNativeTouchObject *
skikobridge_native_touch_get_touch_object_at_index(SkikoBridgeNativeTouchEvent *nativeEvent, int index);

/*
Read the historicalPoint at index from the nativeTouchEvent array
*/
SKIKO_EXPORT SkikoBridgeNativeTouchHistoricalPoint *
skikobridge_native_touch_get_historycal_point_at_index(SkikoBridgeNativeTouchEvent *nativeEvent, int index);

/*
Release the nativeTouchEvent
*/
SKIKO_EXPORT void skikobridge_delete_native_touch_event(SkikoBridgeNativeTouchEvent *nativeEvent);

#endif // SKIKOBRIDGE_MAIN_CPP_INCLUDE_SKIKOBRIDGE_SKIKOBRIDGEOHOSTOUCHEVENT_H_
