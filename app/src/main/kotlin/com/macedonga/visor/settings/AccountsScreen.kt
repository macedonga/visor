package com.macedonga.visor.settings

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.connection.AccountLinking
import com.macedonga.visor.connection.LinkPrompt
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class AccountsModel @Inject constructor(linking: AccountLinking, prompt: LinkPrompt, log: EventLog) : ViewModel() {
    val accounts = Accounts(viewModelScope, linking, prompt.asked, prompt::answered, log)
}

/** The shared page over the app's account linking and what a Display app last asked for. */
@Composable
fun AccountsScreen(model: AccountsModel = hiltViewModel()) = AccountsPage(model.accounts)
