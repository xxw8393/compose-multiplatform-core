# Copyright (c) 2026 Huawei Device Co., Ltd.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

# Run at ninja build time (cmake -P), not at configure time.
# Preserve explicit build version overrides. Otherwise use this checkout's
# Compose publication version. Reused native build directories may skip
# configure, so read both the environment and publication settings here.

if(NOT DEFINED OUT OR OUT STREQUAL "")
    message(FATAL_ERROR "OUT is required")
endif()

set(_cpf_cmp_version "")
set(_cpf_cmp_version_from "")
foreach(_cpf_cmp_env_name COMPOSE_CUSTOM_VERSION DEPLOY_VERSION_EFFECTIVE DEPLOY_VERSION)
    if(_cpf_cmp_version STREQUAL "")
        set(_cpf_cmp_env_value "$ENV{${_cpf_cmp_env_name}}")
        string(STRIP "${_cpf_cmp_env_value}" _cpf_cmp_env_value)
        if(NOT _cpf_cmp_env_value STREQUAL "")
            set(_cpf_cmp_version "${_cpf_cmp_env_value}")
            set(_cpf_cmp_version_from "${_cpf_cmp_env_name}")
        endif()
    endif()
endforeach()

if(_cpf_cmp_version STREQUAL "")
    set(_cpf_cmp_root "${CMAKE_CURRENT_LIST_DIR}")
    while(NOT EXISTS "${_cpf_cmp_root}/gradle.properties")
        get_filename_component(_cpf_cmp_parent "${_cpf_cmp_root}" DIRECTORY)
        if(_cpf_cmp_parent STREQUAL _cpf_cmp_root)
            message(FATAL_ERROR "Cannot find the Compose publication gradle.properties")
        endif()
        set(_cpf_cmp_root "${_cpf_cmp_parent}")
    endwhile()
    file(STRINGS "${_cpf_cmp_root}/gradle.properties" _cpf_cmp_publication_version
        REGEX "^jetbrains\\.publication\\.version\\.COMPOSE[ \t]*=")
    list(LENGTH _cpf_cmp_publication_version _cpf_cmp_version_count)
    if(NOT _cpf_cmp_version_count EQUAL 1)
        message(FATAL_ERROR "Expected one jetbrains.publication.version.COMPOSE setting")
    endif()
    string(REGEX REPLACE "^[^=]*=" "" _cpf_cmp_version "${_cpf_cmp_publication_version}")
    string(STRIP "${_cpf_cmp_version}" _cpf_cmp_version)
    set(_cpf_cmp_version_from "jetbrains.publication.version.COMPOSE")
endif()

if(_cpf_cmp_version STREQUAL "" OR _cpf_cmp_version MATCHES "[\r\n\"\\\\]")
    message(FATAL_ERROR
        "CPF CMP version from ${_cpf_cmp_version_from} cannot be embedded in a C string: ${_cpf_cmp_version}")
endif()

set(_cpf_cmp_header "#define CPF_CMP_VERSION \"${_cpf_cmp_version}\"\n")
set(_cpf_cmp_changed TRUE)
if(EXISTS "${OUT}")
    file(READ "${OUT}" _cpf_cmp_existing)
    if(_cpf_cmp_existing STREQUAL _cpf_cmp_header)
        set(_cpf_cmp_changed FALSE)
    endif()
endif()

if(_cpf_cmp_changed)
    file(WRITE "${OUT}" "${_cpf_cmp_header}")
endif()

message(STATUS "CPF CMP vendor banner version: ${_cpf_cmp_version} (${_cpf_cmp_version_from})")
