package com.macedonga.visor.connection

import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.login.MetaLogin
import javax.inject.Inject
import javax.inject.Singleton

/** The app's [AccountLinks], over its Meta login. */
@Singleton
class AccountLinking @Inject constructor(connection: GlassesConnection, login: MetaLogin, log: EventLog) :
    AccountLinks(connection, login.source, { login.deviceId }, log)
