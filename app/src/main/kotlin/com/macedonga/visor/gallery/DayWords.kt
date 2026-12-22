package com.macedonga.visor.gallery

import androidx.compose.runtime.Composable
import java.time.LocalDate

/** [dayTitle] for a date as the rest of the app keeps them. */
@Composable
fun dayTitle(date: LocalDate): String = dayTitle(date.toEpochDay())
