package com.example.spectests

import org.junit.Assert.assertTrue
import org.junit.Test

class AgendaSpecTest {

    private val screen = "com/example/ui/screens/productivity/CalendarAlarmsScreen.kt"

    // AGD-R01: seletor de visão com três modos: mês, semana e dia
    @Test
    fun test_AGD_R01_view_mode_selector() {
        val s = src(screen)
        assertTrue(s.contains("viewMode"))
        assertTrue(s.contains("visao_mes") && s.contains("visao_semana") && s.contains("visao_dia"))
    }

    // AGD-R02: visão semana lista eventos agrupados por dia nos 7 dias da semana
    @Test
    fun test_AGD_R02_week_view_seven_days() {
        val s = src(screen)
        assertTrue(s.contains("0 until 7"))
        assertTrue(s.contains("weekStrings"))
        assertTrue(s.contains("eventos_da_semana_x"))
    }

    // AGD-R03: visão dia lista só eventos do dia selecionado, ordenados por horário
    @Test
    fun test_AGD_R03_day_view_filters_selected_day() {
        val s = src(screen)
        assertTrue(s.contains("it.dateString == selectedDayString"))
        assertTrue(s.contains("eventos_do_dia_x"))
    }

    // AGD-R04: visões usam a mesma fonte de eventos (localCalendarEvents)
    @Test
    fun test_AGD_R04_shared_event_source() {
        val s = src(screen)
        // todas as visões filtram sobre localCalendarEvents
        assertTrue(s.contains("localCalendarEvents.filter"))
        assertTrue(s.contains("evt_"))
        assertTrue(s.contains("CalendarContract.Events.CONTENT_URI"))
    }
}
