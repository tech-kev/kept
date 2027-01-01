import { CodeBlocksDirective } from './components/code-blocks/code-blocks.directive';
import { NotePreviewDirective } from './components/notes/note-preview.directive';
import { NotePreviewImagesComponent } from './components/notes/note-preview-images.component';
import { APP_INITIALIZER, NgModule } from '@angular/core';
import { BrowserModule } from '@angular/platform-browser';
import { FormsModule } from '@angular/forms';
import { HTTP_INTERCEPTORS, provideHttpClient, withInterceptorsFromDi } from '@angular/common/http';
import { AppComponent } from './app.component';
import { MainComponent } from './components/main/main.component';
import { NavComponent } from './components/sidenav/sidenav.component';
import { CatalogReorderDirective } from './components/sidenav/catalog-reorder.directive';
import { NavbarComponent } from './components/navbar/navbar.component';
import { NotesComponent } from './components/notes/notes.component';
import { InputComponent } from './components/input/input.component';
import { NoteAppearancePickerComponent } from './components/note-appearance-picker/note-appearance-picker.component';
import { ph } from './pipes/ph.pipe';
import { AppRoutingModule } from './app-routing.module';
import { CboxSortPipe } from './pipes/cbox-sort.pipe';
import { CboxDonePipe } from './pipes/cbox-done.pipe';
import { NotesToolsPipe } from './pipes/notes-tools.pipe';
import { SetupComponent } from './components/auth/setup/setup.component';
import { LoginComponent } from './components/auth/login/login.component';
import { UserManagementComponent } from './components/auth/user-management/user-management.component';
import { RegisterComponent } from './components/auth/register/register.component';
import { InviteAcceptComponent } from './components/auth/invite-accept/invite-accept.component';
import { SettingsComponent } from './components/settings/settings.component';
import { ReminderNotificationComponent } from './components/reminder/reminder-notification.component';
import { LinkPreviewComponent } from './components/link-preview/link-preview.component';
import { KeepLinkStripComponent } from './components/keep-link-strip/keep-link-strip.component'; // Fork tech-kev (SOF-90)
import { KeepReminderComponent } from './components/keep-reminder/keep-reminder.component'; // Fork tech-kev (SOF-106)
import { KeepSheetComponent } from './components/keep-sheet/keep-sheet.component'; // Fork tech-kev (SOF-106)
import { KeepNoteFindComponent } from './components/keep-note-find/keep-note-find.component'; // Fork tech-kev (SOF-106)
import { KeepImageViewerComponent } from './components/keep-image-viewer/keep-image-viewer.component'; // Fork tech-kev
import { KeepReminderSettingsComponent } from './components/keep-reminder-settings/keep-reminder-settings.component'; // Fork tech-kev (SOF-106)
import { KeepMarqueeSelectDirective } from './components/keep-marquee/keep-marquee-select.directive'; // Fork tech-kev (SOF-124)
import { ManagedNoticeBannerComponent } from './components/managed-notice-banner/managed-notice-banner.component';
import { MergeDialogComponent } from './components/merge-dialog/merge-dialog.component';
import { QuickAddSavedComponent } from './components/quick-add-saved/quick-add-saved.component';
import { AuthExpiredInterceptor } from './services/auth-expired.interceptor';
import { AuthService } from './services/auth.service';
import { WelcomeComponent } from './components/auth/welcome/welcome.component';
import { ConnectionHeadersInterceptor } from './services/connection-headers.interceptor';
import { LocationMapPickerComponent } from './components/location-map-picker/location-map-picker.component';
import { TranslatePipe, provideTranslateService } from '@ngx-translate/core';
import { BundledTranslationLoader, I18nService } from './i18n/i18n.service';
import { UiTextPipe, UiPluralPipe, UiDatePipe } from './i18n/ui-text.pipe';

@NgModule({ declarations: [
        AppComponent,
        UiTextPipe,
        UiPluralPipe,
        UiDatePipe,
        WelcomeComponent,
        MainComponent,
        NavComponent,
        CatalogReorderDirective,
        NoteAppearancePickerComponent,
        NavbarComponent,
        NotesComponent,
        NotePreviewDirective,
        CodeBlocksDirective,
        NotePreviewImagesComponent,
        InputComponent,
        LocationMapPickerComponent,
        ph,
        CboxSortPipe,
        CboxDonePipe,
        NotesToolsPipe,
        SetupComponent,
        LoginComponent,
        UserManagementComponent,
        RegisterComponent,
        InviteAcceptComponent,
        SettingsComponent,
        ReminderNotificationComponent,
        LinkPreviewComponent,
        KeepLinkStripComponent, // Fork tech-kev (SOF-90)
        KeepReminderComponent, // Fork tech-kev (SOF-106)
        KeepSheetComponent, // Fork tech-kev (SOF-106)
        KeepNoteFindComponent, // Fork tech-kev (SOF-106)
        KeepImageViewerComponent, // Fork tech-kev
        KeepReminderSettingsComponent, // Fork tech-kev (SOF-106)
        KeepMarqueeSelectDirective, // Fork tech-kev (SOF-124)
        ManagedNoticeBannerComponent,
        MergeDialogComponent,
        QuickAddSavedComponent,
    ],
    bootstrap: [AppComponent], imports: [BrowserModule, TranslatePipe,
        FormsModule,
        AppRoutingModule], providers: [
        { provide: APP_INITIALIZER, useFactory: (auth: AuthService) => () => auth.initializeBrowserSession(), deps: [AuthService], multi: true },
        provideTranslateService({ fallbackLang: 'en', lang: 'en', loader: BundledTranslationLoader }),
        { provide: APP_INITIALIZER, useFactory: (i18n: I18nService) => () => i18n.initialize(), deps: [I18nService], multi: true },
        { provide: HTTP_INTERCEPTORS, useClass: ConnectionHeadersInterceptor, multi: true },
        { provide: HTTP_INTERCEPTORS, useClass: AuthExpiredInterceptor, multi: true },
        provideHttpClient(withInterceptorsFromDi())
    ] })
export class AppModule { }
