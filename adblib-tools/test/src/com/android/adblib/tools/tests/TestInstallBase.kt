/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.adblib.tools.tests

import com.android.adblib.testingutils.FakeAdbController
import com.android.adblib.testingutils.FakeAdbControllerRule
import com.android.adblib.testingutils.FakeDeviceController
import com.android.fakeadbserver.DeviceState
import com.android.sdklib.AndroidApiLevel
import org.junit.Rule
import org.junit.rules.ExpectedException

open class TestInstallBase {

  @JvmField @Rule val fakeAdbRule = FakeAdbControllerRule()

  @JvmField @Rule var exceptionRule: ExpectedException = ExpectedException.none()

  protected val fakeAdb
    get() = fakeAdbRule.fakeAdb

  protected val session
    get() = fakeAdbRule.adbSession

  protected val hostServices
    get() = session.hostServices

  protected val deviceServices
    get() = session.deviceServices

  protected fun addFakeDevice(fakeAdb: FakeAdbController, api: Int): FakeDeviceController {
    val fakeDevice =
      fakeAdb.connectDevice(
        "1234",
        "test1",
        "test2",
        "model",
        AndroidApiLevel(api),
        DeviceState.HostConnectionType.USB,
      )
    fakeDevice.deviceStatus = DeviceState.DeviceStatus.ONLINE
    return fakeDevice
  }
}
