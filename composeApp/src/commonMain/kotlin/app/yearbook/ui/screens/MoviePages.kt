package app.yearbook.ui.screens

import androidx.compose.runtime.Composable
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.SearchHit
import app.yearbook.ui.WidthClass

@Composable
fun MoviePage(vm: AppViewModel, e: Entity.Movie, width: WidthClass) = EntityScaffold(vm, "Фильм") { EmptyHint("Скоро") }

internal suspend fun AppViewModel.tmdbSearch(query: String): List<SearchHit> = emptyList()
