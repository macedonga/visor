package com.macedonga.visor.connection

import javax.inject.Inject
import javax.inject.Singleton

/** The app's one [RequestBook], which its services write to. */
@Singleton
class RequestLog @Inject constructor() : RequestBook()
