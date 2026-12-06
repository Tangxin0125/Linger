package com.linger.wear.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.linger.wear.data.AppContainer
import com.linger.wear.data.network.NavidromeNativeClient
import com.linger.wear.data.repo.MusicRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private data class CatalogRequest(
    val repository: MusicRepository,
    val client: NavidromeNativeClient,
    val sort: String,
    val order: String,
    val filters: Map<String, String>,
)

private class CatalogPagingCache<T : Any> : ViewModel() {
    private var request: CatalogRequest? = null
    private var flow: Flow<PagingData<T>>? = null
    private var job: Job? = null

    fun pages(
        next: CatalogRequest?,
        clients: Flow<NavidromeNativeClient?>,
        create: () -> Flow<PagingData<T>>,
    ): Flow<PagingData<T>>? {
        if (request != next) {
            job?.cancel()
            request = next
            job = null
            flow = null
            next?.let { active ->
                val context = viewModelScope.coroutineContext
                val cacheJob = SupervisorJob(context[Job])
                val scope = CoroutineScope(context + cacheJob)
                job = cacheJob
                flow = create().cachedIn(scope)
                scope.launch {
                    clients.first { it !== active.client }
                    if (job === cacheJob) {
                        request = null
                        flow = null
                        job = null
                    }
                    cacheJob.cancel()
                }
            }
        }
        return flow
    }
}

@Composable
internal fun <T : Any> rememberCatalogPages(
    kind: String,
    container: AppContainer,
    online: Boolean,
    sort: String,
    order: String,
    filters: Map<String, String> = emptyMap(),
    create: (MusicRepository, Map<String, String>) -> Flow<PagingData<T>>,
): Flow<PagingData<T>>? {
    val api = container.musicApi
    val clientFlow = remember(api) { api.activeSession.map { it?.native }.distinctUntilChanged() }
    val client = clientFlow.collectAsStateWithLifecycle(initialValue = api.session?.native).value
    val owner = LocalViewModelStoreOwner.current as? NavBackStackEntry
    val cache = if (owner != null) {
        viewModel<CatalogPagingCache<T>>(
            viewModelStoreOwner = owner,
            key = "catalog:$kind",
            factory = viewModelFactory { initializer { CatalogPagingCache<T>() } },
        )
    } else null
    val request = if (online && client != null) {
        CatalogRequest(container.musicRepository, client, sort, order, filters.toMap())
    } else null
    return remember(cache, request) {
        val createPages = { checkNotNull(request).let { create(it.repository, it.filters) } }
        if (cache != null) cache.pages(request, clientFlow, createPages)
        else request?.let { createPages() }
    }
}
