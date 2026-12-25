package com.macedonga.visor.shared

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import platform.CallKit.CXCall
import platform.CallKit.CXCallObserver
import platform.CallKit.CXCallObserverDelegateProtocol
import platform.darwin.NSObject

/** Whether a call rings or runs, in the Phone app or another that uses CallKit. */
internal fun calls(): Flow<Boolean> = callbackFlow {
    val observer = CXCallObserver()
    val delegate = object : NSObject(), CXCallObserverDelegateProtocol {
        override fun callObserver(callObserver: CXCallObserver, callChanged: CXCall) {
            trySend(callObserver.calls.any { (it as? CXCall)?.hasEnded == false })
        }
    }
    // A null queue is the main one. The observer holds its delegate weakly, so this flow keeps both.
    observer.setDelegate(delegate, null)
    trySend(observer.calls.any { (it as? CXCall)?.hasEnded == false })
    awaitClose { delegate.let { observer.setDelegate(null, null) } }
}
