/*
 * Copyright (c) 2026 Huawei Device Co., Ltd.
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

// Fixed identity: a strong OBJECT definition, retained after stripping.
// Ninja generates the quoted version before compiling this translation unit.
#include "CpfCmpVersion.h"

#if __has_attribute(retain)
#define CPF_CMP_BANNER_ATTR __attribute__((used, retain, visibility("default")))
#else
#define CPF_CMP_BANNER_ATTR __attribute__((used, visibility("default")))
#endif

extern "C" CPF_CMP_BANNER_ATTR
const char Compose_cpfCmpVendorInfo[] = "CPF-CMP/" CPF_CMP_VERSION;
