package app.yearbook.ui.screens

import androidx.compose.runtime.Composable
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.WidthClass

@Composable
fun TrackPage(vm: AppViewModel, id: String, width: WidthClass) = EntityScaffold(vm, "Трек") { EmptyHint("Скоро") }

@Composable
fun ArtistPage(vm: AppViewModel, id: String, width: WidthClass) = EntityScaffold(vm, "Исполнитель") { EmptyHint("Скоро") }

@Composable
fun AlbumPage(vm: AppViewModel, id: String, width: WidthClass) = EntityScaffold(vm, "Альбом") { EmptyHint("Скоро") }
