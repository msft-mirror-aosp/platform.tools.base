/*
 * Copyright (C) 2026 The Android Open Source Project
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
package com.android.adblib.testingutils.daemon

import com.android.adblib.AdbActivityManagerServicesTest
import com.android.adblib.AdbDeviceServicesTest
import com.android.adblib.AdbDeviceSyncServicesSendV2Test
import com.android.adblib.AdbDeviceSyncServicesTest
import com.android.adblib.AdbHostServicesTest
import com.android.adblib.AdbSessionTest
import com.android.adblib.ConnectedDeviceTest
import com.android.adblib.ConnectedDevicesTrackerTest
import com.android.adblib.testingutils.FakeAdbControllerRule
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.runner.RunWith
import org.junit.runners.Suite

/** Runs the Bucket A `adblib` integration test suite out-of-process against `fakeadbserver_daemon`. */
@RunWith(Suite::class)
@Suite.SuiteClasses(
  AdbHostServicesTest::class,
  AdbSessionTest::class,
  AdbDeviceServicesTest::class,
  AdbActivityManagerServicesTest::class,
  ConnectedDeviceTest::class,
  ConnectedDevicesTrackerTest::class,
  AdbDeviceSyncServicesTest::class,
  AdbDeviceSyncServicesSendV2Test::class,
)
class AdblibDaemonTestSuite {
  companion object {
    @JvmStatic
    @BeforeClass
    fun verifyDaemonBackendEnabled() {
      assertEquals(
        "adblib.daemon.tests must run with DaemonFakeAdbControllerFactory",
        DaemonFakeAdbControllerFactory::class.java.name,
        System.getProperty(FakeAdbControllerRule.FACTORY_PROPERTY),
      )
    }
  }
}
