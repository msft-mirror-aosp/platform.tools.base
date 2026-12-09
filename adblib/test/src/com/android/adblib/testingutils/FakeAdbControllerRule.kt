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
package com.android.adblib.testingutils

import com.android.adblib.AdbSession
import com.android.adblib.AdbSessionHost
import com.android.adblib.SOCKET_CONNECT_TIMEOUT_MS
import java.time.Duration
import org.junit.rules.ExternalResource

/**
 * Manages the lifecycle of a [FakeAdbController] and [AdbSession] for tests.
 *
 * By default this uses [InProcessFakeAdbController]. When the JVM system property [FACTORY_PROPERTY] is set, the named
 * [FakeAdbControllerFactory] class is instantiated and used instead (for example, to run tests against `fakeadbserver_daemon`).
 */
open class FakeAdbControllerRule(private val configure: (FakeAdbController.() -> Unit)? = null) : ExternalResource() {

  lateinit var fakeAdb: FakeAdbController
    private set

  lateinit var host: TestingAdbSessionHost
    private set

  lateinit var adbSession: AdbSession
    private set

  public override fun before() {
    val controller = createController()
    try {
      configure?.invoke(controller)
      fakeAdb = controller
      val sessionHost = TestingAdbSessionHost()
      try {
        host = sessionHost
        adbSession = createTestAdbSession(sessionHost)
      } catch (t: Throwable) {
        runCatching { sessionHost.close() }
        throw t
      }
    } catch (t: Throwable) {
      runCatching { controller.close() }
      throw t
    }
  }

  override fun after() {
    var firstError: Throwable? = null
    fun closeSafely(block: () -> Unit) {
      try {
        block()
      } catch (t: Throwable) {
        if (firstError == null) firstError = t else firstError!!.addSuppressed(t)
      }
    }
    if (::adbSession.isInitialized) closeSafely { adbSession.close() }
    if (::host.isInitialized) closeSafely { host.close() }
    if (::fakeAdb.isInitialized) closeSafely { fakeAdb.close() }
    firstError?.let { throw it }
  }

  fun createChannelProvider(): FakeAdbServerProvider.TestingChannelProvider {
    return fakeAdb.createChannelProvider(host)
  }

  fun createTestAdbSession(host: AdbSessionHost): AdbSession {
    return AdbSession.create(
      host,
      createChannelProvider(),
      Duration.ofMillis(SOCKET_CONNECT_TIMEOUT_MS),
    )
  }

  companion object {
    const val FACTORY_PROPERTY = "adblib.fakeadb.controller.factory"

    private fun createController(): FakeAdbController {
      val factoryClassName = System.getProperty(FACTORY_PROPERTY)?.trim()
      if (factoryClassName.isNullOrEmpty()) {
        return InProcessFakeAdbController()
      }
      val clazz = Class.forName(factoryClassName)
      val factory =
        clazz.getDeclaredConstructor().newInstance() as? FakeAdbControllerFactory
          ?: throw IllegalStateException("$factoryClassName does not implement FakeAdbControllerFactory")
      return factory.create()
    }
  }
}
