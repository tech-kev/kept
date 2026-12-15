import { Component, ElementRef, EventEmitter, HostBinding, HostListener, Input, OnDestroy, OnInit, Output } from '@angular/core';
import { ReminderRepeatRule, ReminderRepeatType } from 'src/app/interfaces/reminder';
import { uiLocale, uiPlural, uiText } from 'src/app/i18n/messages';
import { ForkUiPreferencesService, ReminderPreset, ReminderTimeSlots } from 'src/app/services/fork-ui-preferences.service';
import { UserPreferencesService } from 'src/app/services/user-preferences.service';
import { isNativePhonePlatform } from 'src/app/utils/platform';
import { listenForEscape } from 'src/app/utils/keep-escape';

export interface KeepReminderResult {
  date: Date;
  repeatRule: ReminderRepeatRule | null;
}

export interface KeepReminderExisting {
  dueAtUtc: string | null;
  repeatRule: string | ReminderRepeatRule | null;
}

type View = 'presets' | 'dialog' | 'date' | 'time' | 'custom';
type Dropdown = 'date' | 'time' | 'repeat' | null;
type RepeatChoice = Exclude<ReminderRepeatType, 'custom_days'> | 'custom';
type CustomUnit = 'days' | 'weeks';

interface PresetRow { label: string; time: string; date: Date }
interface CalendarDay { date: Date; day: number; disabled: boolean; today: boolean; selected: boolean }

const DAY_MS = 86_400_000;
const PRESET_WEEKDAYS: Record<string, number> = {
  next_monday: 1, next_tuesday: 2, next_wednesday: 3, next_thursday: 4, next_friday: 5, next_saturday: 6, next_sunday: 0
};

/**
 * Fork tech-kev (SOF-106, SOF-110): Erinnerungen wie in Google Keep.
 *
 * 1. „Später erinnern“ mit drei Vorgaben aus den Einstellungen (Telefon: Bottom
 *    Sheet, Browser: Menü am Glockensymbol).
 * 2. „Datum und Uhrzeit auswählen“ mit Auswahl für Tag, Uhrzeit und Wiederholung.
 * 3. Kalender, Uhr (24 Stunden oder AM/PM nach Einstellung) und eine eigene
 *    Ansicht für benutzerdefinierte Wiederholungen.
 *
 * Ortserinnerungen bietet die Komponente bewusst nicht an. Der Code dafür bleibt
 * im Editor (input.component) erhalten und wird vielleicht später wieder gebraucht.
 */
@Component({
  selector: 'app-keep-reminder',
  templateUrl: './keep-reminder.component.html',
  styleUrls: ['./keep-reminder.component.scss'],
  standalone: false
})
export class KeepReminderComponent implements OnInit, OnDestroy {
  /** sheet = Telefon (Bottom Sheet), menu = Browser (Menü am Auslöser). */
  @Input() mode: 'sheet' | 'menu' = 'sheet';
  @Input() anchor?: HTMLElement | null;
  /** Vorhandene Erinnerung: öffnet direkt den Dialog mit „Löschen“. */
  @Input() existing: KeepReminderExisting | null = null;
  @Output() saved = new EventEmitter<KeepReminderResult>();
  @Output() removed = new EventEmitter<void>();
  @Output() closed = new EventEmitter<void>();

  @HostBinding('class.kr-app') readonly app = isNativePhonePlatform();

  view: View = 'presets';
  dropdown: Dropdown = null;
  menuStyle: Record<string, string> = {};

  // Werte im Dialog
  day = startOfDay(new Date());
  hour = 9;
  minute = 0;
  repeat: RepeatChoice = 'none';
  customInterval = 2;
  customUnit: CustomUnit = 'days';

  // Kalender
  calendarMonth = startOfMonth(new Date());
  pickedDay = startOfDay(new Date());
  yearPicker = false;
  dateInputMode = false;
  dateInputValue = '';

  // Uhr
  clockStage: 'hour' | 'minute' = 'hour';
  pickedHour = 9;
  pickedMinute = 0;
  timeInputMode = false;
  private dragging = false;

  // Benutzerdefinierte Wiederholung
  draftInterval = 2;
  draftUnit: CustomUnit = 'days';

  constructor(private host: ElementRef<HTMLElement>, private forkUi: ForkUiPreferencesService, private preferences: UserPreferencesService) {}

  ngOnInit() {
    // Am <body> hängen: Im Browser ist das Editor-Fenster transformiert, dort wäre
    // position: fixed sonst relativ zum Fenster statt zum Bildschirm.
    document.body.appendChild(this.host.nativeElement);
    this.stopEscape = listenForEscape(() => this.onEscape());
    if (this.existing?.dueAtUtc) {
      this.applyExisting(this.existing);
      this.view = 'dialog';
    } else {
      this.applyDefaultDialogValues();
      this.view = this.presetRows().length ? 'presets' : 'dialog';
    }
    this.positionMenu();
  }

  private stopEscape?: () => void;

  ngOnDestroy() {
    this.stopEscape?.();
    this.host.nativeElement.remove();
  }

  // ---------------------------------------------------------------------------
  // Allgemein

  get twentyFourHour() { return this.preferences.value.useTwentyFourHourTime; }

  get isEditing() { return !!this.existing?.dueAtUtc; }

  close() {
    this.closed.emit();
  }

  /** Escape und Android-Zurück (siehe utils/keep-escape.ts): erst Auswahlliste, dann Unteransicht, dann schließen. */
  onEscape() {
    if (this.dropdown) { this.dropdown = null; return; }
    if (this.view === 'date' || this.view === 'time' || this.view === 'custom') { this.view = 'dialog'; return; }
    this.close();
  }

  @HostListener('window:resize')
  positionMenu() {
    if (this.mode !== 'menu' || !this.anchor) { this.menuStyle = {}; return; }
    const rect = this.anchor.getBoundingClientRect();
    const width = 300;
    const left = Math.max(8, Math.min(rect.left, window.innerWidth - width - 8));
    const below = window.innerHeight - rect.bottom;
    this.menuStyle = below > 260
      ? { left: `${left}px`, top: `${rect.bottom + 4}px` }
      : { left: `${left}px`, bottom: `${window.innerHeight - rect.top + 4}px` };
  }

  formatTime(hour: number, minute: number) {
    const date = new Date(2000, 0, 1, hour, minute);
    if (this.twentyFourHour) return `${pad(hour)}:${pad(minute)}`;
    return date.toLocaleTimeString(uiLocale(), { hour: 'numeric', minute: '2-digit', hour12: true });
  }

  private formatTimeString(value: string) {
    const [hour, minute] = value.split(':').map(Number);
    return this.formatTime(hour, minute);
  }

  // ---------------------------------------------------------------------------
  // Vorgaben „Später erinnern“

  presetRows(): PresetRow[] {
    const now = Date.now();
    return this.forkUi.reminderPresets
      .map(preset => ({ preset, date: presetDate(preset, new Date()) }))
      .filter(({ date }) => date.getTime() > now)
      .map(({ preset, date }) => ({ label: this.presetLabel(preset), time: this.formatTimeString(preset.time), date }));
  }

  private presetLabel(preset: ReminderPreset) {
    const hour = Number(preset.time.slice(0, 2));
    switch (preset.day) {
      case 'today': return uiText('keep_reminder.later_today');
      case 'tomorrow': return uiText(hour < 12 ? 'keep_reminder.tomorrow_morning' : hour < 17 ? 'keep_reminder.tomorrow_afternoon' : 'keep_reminder.tomorrow_evening');
      case 'day_after_tomorrow': return uiText('keep_reminder.day_after_tomorrow');
      default: {
        const weekday = PRESET_WEEKDAYS[preset.day];
        const name = new Intl.DateTimeFormat(uiLocale(), { weekday: 'long' }).format(new Date(2024, 0, 7 + weekday, 12));
        return uiText('keep_reminder.next_weekday', { day: name });
      }
    }
  }

  choosePreset(row: PresetRow) {
    const repeatRule: ReminderRepeatRule | null = this.forkUi.reminderMoveToTop ? { type: 'none', moveToTopOnTrigger: true } : null;
    this.saved.emit({ date: row.date, repeatRule });
  }

  openDialog() {
    this.view = 'dialog';
    this.dropdown = null;
  }

  // ---------------------------------------------------------------------------
  // Dialog „Datum und Uhrzeit auswählen“

  private applyDefaultDialogValues() {
    // Wie Keep: etwa drei Stunden später, auf die nächste halbe Stunde gerundet.
    const start = new Date(Date.now() + 165 * 60_000);
    start.setSeconds(0, 0);
    const rest = start.getMinutes() % 30;
    if (rest) start.setMinutes(start.getMinutes() + 30 - rest);
    this.day = startOfDay(start);
    this.hour = start.getHours();
    this.minute = start.getMinutes();
    this.repeat = 'none';
  }

  private applyExisting(existing: KeepReminderExisting) {
    const due = new Date(existing.dueAtUtc!);
    if (Number.isNaN(due.getTime())) { this.applyDefaultDialogValues(); return; }
    this.day = startOfDay(due);
    this.hour = due.getHours();
    this.minute = due.getMinutes();
    const rule = parseRule(existing.repeatRule);
    if (!rule || rule.type === 'none') this.repeat = 'none';
    else if (rule.type === 'custom_days') {
      const days = Math.max(1, Math.floor(Number(rule.intervalDays) || 1));
      this.repeat = 'custom';
      if (days % 7 === 0) { this.customUnit = 'weeks'; this.customInterval = days / 7; }
      else { this.customUnit = 'days'; this.customInterval = days; }
    } else this.repeat = rule.type;
  }

  get dialogTitle() {
    return uiText(this.isEditing ? 'keep_reminder.edit_reminder' : 'keep_reminder.pick_date_time');
  }

  get dayLabel() {
    const today = startOfDay(new Date());
    const diff = Math.round((this.day.getTime() - today.getTime()) / DAY_MS);
    const options: Intl.DateTimeFormatOptions = { day: 'numeric', month: 'long' };
    if (this.day.getFullYear() !== today.getFullYear()) options.year = 'numeric';
    if (diff === 0 || diff === 1) return `${uiText(diff ? 'keep_reminder.tomorrow' : 'keep_reminder.today')}, ${this.day.toLocaleDateString(uiLocale(), options)}`;
    return this.day.toLocaleDateString(uiLocale(), options);
  }

  get timeLabel() { return this.formatTime(this.hour, this.minute); }

  get repeatLabel() {
    if (this.repeat === 'custom') return this.customLabel(this.customInterval, this.customUnit);
    return this.repeatOptions.find(option => option.value === this.repeat)?.label || '';
  }

  get repeatOptions(): Array<{ value: RepeatChoice; label: string }> {
    return [
      { value: 'none', label: uiText('keep_reminder.repeat_none') },
      { value: 'daily', label: uiText('common.daily') },
      { value: 'weekly', label: uiText('common.weekly') },
      { value: 'monthly', label: uiText('common.monthly') },
      { value: 'yearly', label: uiText('keep_reminder.repeat_yearly') },
      { value: 'custom', label: uiText('keep_reminder.repeat_custom') }
    ];
  }

  get dayOptions() {
    const today = startOfDay(new Date());
    return [
      { label: uiText('keep_reminder.today'), date: today },
      { label: uiText('keep_reminder.tomorrow'), date: addDays(today, 1) },
      // Kevin will statt „Nächsten Montag“ wie in Keep „Übermorgen“ (SOF-106).
      { label: uiText('keep_reminder.day_after_tomorrow'), date: addDays(today, 2) }
    ];
  }

  get timeOptions() {
    const slots: ReminderTimeSlots = this.forkUi.reminderTimeSlots;
    const isToday = sameDay(this.day, new Date());
    const now = new Date();
    return ([['morning', 'keep_reminder.morning'], ['afternoon', 'keep_reminder.afternoon'], ['evening', 'keep_reminder.evening']] as const)
      .map(([slot, key]) => {
        const [hour, minute] = slots[slot].split(':').map(Number);
        return { label: uiText(key), time: this.formatTime(hour, minute), hour, minute,
          disabled: isToday && (hour < now.getHours() || (hour === now.getHours() && minute <= now.getMinutes())) };
      });
  }

  toggleDropdown(which: Exclude<Dropdown, null>, event: Event) {
    event.stopPropagation();
    this.dropdown = this.dropdown === which ? null : which;
  }

  chooseDay(date: Date) {
    this.day = date;
    this.dropdown = null;
  }

  chooseTime(hour: number, minute: number) {
    this.hour = hour;
    this.minute = minute;
    this.dropdown = null;
  }

  chooseRepeat(value: RepeatChoice) {
    this.dropdown = null;
    if (value === 'custom') { this.openCustom(); return; }
    this.repeat = value;
  }

  get selectedDate() {
    const date = new Date(this.day);
    date.setHours(this.hour, this.minute, 0, 0);
    return date;
  }

  get inPast() { return this.selectedDate.getTime() <= Date.now(); }

  save() {
    if (this.inPast) return;
    this.saved.emit({ date: this.selectedDate, repeatRule: this.repeatRule() });
  }

  remove() {
    this.removed.emit();
  }

  private repeatRule(): ReminderRepeatRule | null {
    // Gilt für das ganze Konto (Einstellungen), auch beim Bearbeiten vorhandener Erinnerungen.
    const moveToTopOnTrigger = this.forkUi.reminderMoveToTop;
    if (this.repeat === 'none') return moveToTopOnTrigger ? { type: 'none', moveToTopOnTrigger } : null;
    if (this.repeat === 'custom') {
      const days = this.customInterval * (this.customUnit === 'weeks' ? 7 : 1);
      if (days === 1) return { type: 'daily', moveToTopOnTrigger };
      if (days === 7) return { type: 'weekly', moveToTopOnTrigger };
      return { type: 'custom_days', intervalDays: days, moveToTopOnTrigger };
    }
    return { type: this.repeat, moveToTopOnTrigger };
  }

  onDialogClick() {
    this.dropdown = null;
  }

  // ---------------------------------------------------------------------------
  // Kalender

  openDatePicker() {
    this.dropdown = null;
    this.pickedDay = new Date(this.day);
    this.calendarMonth = startOfMonth(this.day);
    this.yearPicker = false;
    this.dateInputMode = false;
    this.view = 'date';
  }

  get pickedDayHeadline() {
    return this.pickedDay.toLocaleDateString(uiLocale(), { day: 'numeric', month: 'short', year: 'numeric' });
  }

  get monthLabel() {
    return this.calendarMonth.toLocaleDateString(uiLocale(), { month: 'long', year: 'numeric' });
  }

  get weekdayLetters() {
    const formatter = new Intl.DateTimeFormat(uiLocale(), { weekday: 'narrow' });
    const first = this.firstWeekday;
    return Array.from({ length: 7 }, (_, index) => formatter.format(new Date(2024, 0, 7 + ((first + index) % 7), 12)));
  }

  /** 1 = Montag (de), 0 = Sonntag (en-US). */
  private get firstWeekday() {
    try {
      const info = (new Intl.Locale(uiLocale() || navigator.language) as any);
      const first = info.getWeekInfo?.().firstDay ?? info.weekInfo?.firstDay;
      if (typeof first === 'number') return first % 7;
    } catch {}
    return (uiLocale() || navigator.language || '').toLowerCase().startsWith('en-us') ? 0 : 1;
  }

  calendarCells(): Array<CalendarDay | null> {
    const month = this.calendarMonth;
    const offset = (month.getDay() - this.firstWeekday + 7) % 7;
    const days = new Date(month.getFullYear(), month.getMonth() + 1, 0).getDate();
    const today = startOfDay(new Date());
    const cells: Array<CalendarDay | null> = Array.from({ length: offset }, () => null);
    for (let day = 1; day <= days; day++) {
      const date = new Date(month.getFullYear(), month.getMonth(), day);
      cells.push({ date, day, disabled: date < today, today: sameDay(date, today), selected: sameDay(date, this.pickedDay) });
    }
    return cells;
  }

  shiftMonth(delta: number) {
    this.calendarMonth = new Date(this.calendarMonth.getFullYear(), this.calendarMonth.getMonth() + delta, 1);
  }

  get canGoBack() {
    return this.calendarMonth > startOfMonth(new Date());
  }

  get years() {
    const year = new Date().getFullYear();
    return Array.from({ length: 12 }, (_, index) => year + index);
  }

  chooseYear(year: number) {
    this.calendarMonth = new Date(year, this.calendarMonth.getMonth(), 1);
    if (this.calendarMonth < startOfMonth(new Date())) this.calendarMonth = startOfMonth(new Date());
    this.yearPicker = false;
  }

  pickDay(cell: CalendarDay) {
    if (cell.disabled) return;
    this.pickedDay = cell.date;
  }

  toggleDateInput() {
    this.dateInputMode = !this.dateInputMode;
    this.dateInputValue = isoDate(this.pickedDay);
  }

  onDateInput(value: string) {
    this.dateInputValue = value;
    const match = value.match(/^(\d{4})-(\d{2})-(\d{2})$/);
    if (!match) return;
    const date = new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3]));
    if (date >= startOfDay(new Date())) {
      this.pickedDay = date;
      this.calendarMonth = startOfMonth(date);
    }
  }

  get todayIso() { return isoDate(new Date()); }

  confirmDate() {
    this.day = this.pickedDay;
    this.view = 'dialog';
  }

  // ---------------------------------------------------------------------------
  // Uhr

  openTimePicker() {
    this.dropdown = null;
    this.pickedHour = this.hour;
    this.pickedMinute = this.minute;
    this.clockStage = 'hour';
    this.timeInputMode = false;
    this.view = 'time';
  }

  get displayHour() {
    if (this.twentyFourHour) return pad(this.pickedHour);
    const hour = this.pickedHour % 12;
    return String(hour === 0 ? 12 : hour);
  }

  get displayMinute() { return pad(this.pickedMinute); }

  get isPm() { return this.pickedHour >= 12; }

  setPeriod(pm: boolean) {
    if (pm && this.pickedHour < 12) this.pickedHour += 12;
    if (!pm && this.pickedHour >= 12) this.pickedHour -= 12;
  }

  /** Zahlen auf dem Zifferblatt mit Position (Mittelpunkt 128/128, Radius 100 bzw. 64 innen). */
  clockNumbers() {
    const items: Array<{ value: number; label: string; x: number; y: number; inner: boolean; selected: boolean }> = [];
    const place = (index: number, radius: number) => {
      const angle = (index / 12) * 2 * Math.PI;
      return { x: 128 + radius * Math.sin(angle), y: 128 - radius * Math.cos(angle) };
    };
    if (this.clockStage === 'minute') {
      for (let index = 0; index < 12; index++) {
        const value = index * 5;
        items.push({ value, label: pad(value), ...place(index, 100), inner: false, selected: this.pickedMinute === value });
      }
      return items;
    }
    if (this.twentyFourHour) {
      for (let index = 0; index < 12; index++) {
        items.push({ value: index, label: String(index), ...place(index, 100), inner: false, selected: this.pickedHour === index });
        const inner = index + 12;
        items.push({ value: inner, label: String(inner), ...place(index, 64), inner: true, selected: this.pickedHour === inner });
      }
      return items;
    }
    for (let index = 0; index < 12; index++) {
      const label = index === 0 ? 12 : index;
      const value = (index % 12) + (this.isPm ? 12 : 0);
      items.push({ value, label: String(label), ...place(index, 100), inner: false, selected: this.pickedHour === value });
    }
    return items;
  }

  /** Zeiger: Winkel in Grad und Länge zur gewählten Zahl. */
  get hand() {
    if (this.clockStage === 'minute') return { angle: this.pickedMinute * 6, length: 100 };
    const inner = this.twentyFourHour && this.pickedHour >= 12;
    return { angle: (this.pickedHour % 12) * 30, length: inner ? 64 : 100 };
  }

  get handEnd() {
    const radians = this.hand.angle * Math.PI / 180;
    return { x: 128 + this.hand.length * Math.sin(radians), y: 128 - this.hand.length * Math.cos(radians) };
  }

  /** Minuten außerhalb der Fünferschritte bekommen einen kleinen Punkt am Zeigerende. */
  get minuteBetweenMarks() { return this.clockStage === 'minute' && this.pickedMinute % 5 !== 0; }

  dialPointerDown(event: PointerEvent) {
    event.preventDefault();
    this.dragging = true;
    (event.currentTarget as HTMLElement).setPointerCapture?.(event.pointerId);
    this.pickFromPointer(event);
  }

  dialPointerMove(event: PointerEvent) {
    if (!this.dragging) return;
    this.pickFromPointer(event);
  }

  dialPointerUp(event: PointerEvent) {
    if (!this.dragging) return;
    this.dragging = false;
    this.pickFromPointer(event);
    if (this.clockStage === 'hour') this.clockStage = 'minute';
  }

  private pickFromPointer(event: PointerEvent) {
    const rect = (event.currentTarget as HTMLElement).getBoundingClientRect();
    const scale = rect.width / 256;
    const x = (event.clientX - rect.left) / scale - 128;
    const y = (event.clientY - rect.top) / scale - 128;
    let angle = Math.atan2(x, -y) * 180 / Math.PI;
    if (angle < 0) angle += 360;
    const distance = Math.hypot(x, y);
    if (this.clockStage === 'minute') {
      this.pickedMinute = Math.round(angle / 6) % 60;
      return;
    }
    const index = Math.round(angle / 30) % 12;
    if (this.twentyFourHour) {
      // Wie Android: außen 0 … 11, innen 12 … 23.
      this.pickedHour = distance < 82 ? index + 12 : index;
    } else {
      this.pickedHour = index + (this.isPm ? 12 : 0);
    }
  }

  onHourInput(value: string) {
    const number = Math.floor(Number(value));
    if (!Number.isFinite(number)) return;
    if (this.twentyFourHour) this.pickedHour = Math.min(23, Math.max(0, number));
    else {
      const hour = Math.min(12, Math.max(1, number)) % 12;
      this.pickedHour = hour + (this.isPm ? 12 : 0);
    }
  }

  onMinuteInput(value: string) {
    const number = Math.floor(Number(value));
    if (Number.isFinite(number)) this.pickedMinute = Math.min(59, Math.max(0, number));
  }

  confirmTime() {
    this.hour = this.pickedHour;
    this.minute = this.pickedMinute;
    this.view = 'dialog';
  }

  // ---------------------------------------------------------------------------
  // Benutzerdefinierte Wiederholung

  openCustom() {
    this.draftInterval = this.repeat === 'custom' ? this.customInterval : 2;
    this.draftUnit = this.repeat === 'custom' ? this.customUnit : 'days';
    this.view = 'custom';
  }

  stepInterval(delta: number) {
    this.draftInterval = Math.min(99, Math.max(1, (Math.floor(Number(this.draftInterval)) || 1) + delta));
  }

  onIntervalInput(value: string) {
    const number = Math.floor(Number(value));
    if (Number.isFinite(number) && number > 0) this.draftInterval = Math.min(99, number);
  }

  customLabel(interval: number, unit: CustomUnit) {
    return uiPlural(unit === 'weeks' ? 'keep_reminder.every_weeks' : 'keep_reminder.every_days', interval);
  }

  /** Die nächsten Termine als Vorschau unter der Auswahl. */
  get customPreview() {
    const step = Math.max(1, this.draftInterval) * (this.draftUnit === 'weeks' ? 7 : 1);
    const first = this.selectedDate;
    return Array.from({ length: 4 }, (_, index) => addDays(first, index * step))
      .map(date => date.toLocaleDateString(uiLocale(), { weekday: 'short', day: 'numeric', month: 'short' }));
  }

  confirmCustom() {
    this.customInterval = Math.max(1, Math.floor(Number(this.draftInterval)) || 1);
    this.customUnit = this.draftUnit;
    this.repeat = 'custom';
    const days = this.customInterval * (this.customUnit === 'weeks' ? 7 : 1);
    if (days === 1) this.repeat = 'daily';
    if (days === 7) this.repeat = 'weekly';
    this.view = 'dialog';
  }

  backToDialog() {
    this.view = 'dialog';
  }
}

function pad(value: number) { return String(value).padStart(2, '0'); }

function startOfDay(date: Date) { return new Date(date.getFullYear(), date.getMonth(), date.getDate()); }

function startOfMonth(date: Date) { return new Date(date.getFullYear(), date.getMonth(), 1); }

function addDays(date: Date, days: number) {
  const result = new Date(date);
  result.setDate(result.getDate() + days);
  return result;
}

function sameDay(a: Date, b: Date) {
  return a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();
}

function isoDate(date: Date) { return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`; }

function parseRule(value: string | ReminderRepeatRule | null): ReminderRepeatRule | null {
  if (!value) return null;
  if (typeof value !== 'string') return value;
  try { return JSON.parse(value); } catch { return null; }
}

/** Zeitpunkt einer Vorgabe relativ zu [now]. */
export function presetDate(preset: ReminderPreset, now: Date): Date {
  const [hour, minute] = preset.time.split(':').map(Number);
  const date = startOfDay(now);
  if (preset.day === 'tomorrow') date.setDate(date.getDate() + 1);
  else if (preset.day === 'day_after_tomorrow') date.setDate(date.getDate() + 2);
  else if (preset.day !== 'today') {
    const target = PRESET_WEEKDAYS[preset.day];
    const diff = ((target - date.getDay() + 7) % 7) || 7;
    date.setDate(date.getDate() + diff);
  }
  date.setHours(hour, minute, 0, 0);
  return date;
}
