package com.horus.audiocompanion.viewmodel

import androidx.lifecycle.ViewModel
import com.horus.audiocompanion.multipoint.AndroidMultipointRepository
import com.horus.audiocompanion.multipoint.MultipointStatusManager
import com.horus.audiocompanion.multipoint.MultipointUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class MultipointViewModel @Inject constructor(
    private val statusManager: MultipointStatusManager,
    private val repository: AndroidMultipointRepository,
) : ViewModel() {
    val state: StateFlow<MultipointUiState> = statusManager.state

    fun refreshObservedLink(hasConnectPermission: Boolean) {
        repository.refreshObservedState(hasConnectPermission)
    }

    fun toggleCallPriority(enabled: Boolean) {
        statusManager.toggleCallPriority(enabled)
    }
}
