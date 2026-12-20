import { uiText } from 'src/app/i18n/messages';
import { Component, OnDestroy, OnInit } from '@angular/core';
import { Capacitor } from '@capacitor/core';
import { ActivatedRoute, Router } from '@angular/router';
import { Subscription } from 'rxjs';
import { AuthService } from 'src/app/services/auth.service';

@Component({
    selector: 'app-login',
    templateUrl: './login.component.html',
    styleUrls: ['../auth-shared.scss'],
    standalone: false
})
export class LoginComponent implements OnInit, OnDestroy {
  username = '';
  password = '';
  totpToken = '';
  error = '';
  isSigningIn = false;
  requires2FA = false;
  registrationEnabled = false;
  oidcEnabled = false;
  oidcName = 'Single sign-on';
  oidcButtonLabel = '';
  oidcRegistrationEnabled = false;
  // Fork tech-kev (SOF-29): an SSO code waiting for Kept's own 2FA code.
  pendingOidcCode = '';
  passwordLoginEnabled = true;
  loadingSignInOptions = true;
  signInOptionsUnavailable = false;
  signInOptionsError = '';
  isChangingServer = false;
  oauthRequest = '';
  private routeSubscription?: Subscription;
  private handledOidcCodes = new Set<string>();

  constructor(private auth: AuthService, private router: Router, private route: ActivatedRoute) { }

  get canChangeServer() {
    return Capacitor.isNativePlatform() && Capacitor.isPluginAvailable('KeptWorkspace');
  }

  async useDifferentServer() {
    if (!this.canChangeServer || this.isChangingServer) return;
    this.isChangingServer = true;
    this.error = '';
    try {
      if (!await this.auth.forgetServerAndRestart()) this.error = uiText('login.update_the_native_kept_app_to_change_servers_from_this_screen');
    } catch (error) {
      this.error = error instanceof Error ? (error.message) : (uiText('auth.could_not_reset_the_server_connection_please_try_again'));
    } finally { this.isChangingServer = false; }
  }

  async ngOnInit() {
    this.signInOptionsLoaded = this.loadSignInOptions();
    this.routeSubscription = this.route.queryParamMap.subscribe(params => {
      this.handleOidcParams(params.get('oidc_code'), params.get('oidc_error'), params.get('oauth_request') || '').catch(console.error);
    });
    void this.auth.getRegistrationSettings().then(settings => {
      this.registrationEnabled = settings.selfRegistrationEnabled;
    }).catch(() => {});
    await this.signInOptionsLoaded;
  }

  private signInOptionsLoaded: Promise<void> = Promise.resolve();

  async loadSignInOptions() {
    this.loadingSignInOptions = true;
    this.signInOptionsUnavailable = false;
    this.signInOptionsError = '';
    try {
      const oidc = await this.auth.getOidcConfig();
      this.oidcEnabled = oidc.enabled;
      this.oidcName = oidc.name;
      this.oidcButtonLabel = oidc.buttonLabel || '';
      this.oidcRegistrationEnabled = oidc.registrationEnabled === true;
      // Older servers do not expose a password-login policy.
      this.passwordLoginEnabled = oidc.passwordLoginEnabled !== false;
      if (!this.passwordLoginEnabled) {
        this.password = this.totpToken = '';
        this.requires2FA = false;
      }
    } catch (error: any) {
      this.signInOptionsUnavailable = true;
      this.signInOptionsError = error?.status === 402 && error?.error?.code === 'CLOUD_SUSPENDED' ? (uiText('login.this_server_s_kept_cloud_plan_has_ended_so_it_s_paused')) : (uiText('login.could_not_load_sign_in_options_check_your_connection_and_try_agai'));
    } finally {
      this.loadingSignInOptions = false;
    }
  }

  ngOnDestroy() {
    this.routeSubscription?.unsubscribe();
  }

  private async handleOidcParams(oidcCode: string | null, oidcError: string | null, oauthRequest: string) {
    this.oauthRequest = oauthRequest;
    if (oidcError) {
      // Fork tech-kev (SOF-29): messages naming the provider need its configured name.
      await this.signInOptionsLoaded;
      const name = this.oidcName;
      const messages: Record<string, string> = {
        no_account: uiText('login.no_kept_account_is_linked_to_this_value0_sign_in_please_contact', { value0: name }),
        provider_unavailable: uiText('login.value0_is_not_reachable_right_now_please_try_again_later', { value0: name }),
        group_denied: uiText('login.your_value0_account_is_not_allowed_to_use_kept_please_contact_y', { value0: name }),
        pending_approval: 'Your account was created. An administrator must approve it before you can sign in.',
        account_unavailable: 'Your account is awaiting approval or has been disabled. Please contact your administrator.'
      };
      // Fork tech-kev (SOF-139): name the server's reason (e.g. expired,
      // provider_error, token_exchange_failed) so a failure can be traced in its log.
      this.error = messages[oidcError] || `${uiText('Single sign-on could not be completed. Please try again.')} (${oidcError})`;
      return;
    }
    if (!oidcCode || this.handledOidcCodes.has(oidcCode)) return;
    this.handledOidcCodes.add(oidcCode);
    this.isSigningIn = true;
    this.error = '';
    try {
      await this.auth.exchangeOidcCode(oidcCode);
      this.finishLogin();
    } catch (e: any) {
      if (e?.error?.requires2FA) {
        // The account uses Kept's 2FA and the provider reported no MFA: ask for the code.
        this.pendingOidcCode = oidcCode;
        this.requires2FA = true;
        return;
      }
      // Fork tech-kev (SOF-139): without a server message, say whether the server answered at all.
      this.error = e?.error?.error || `${uiText('Single sign-on could not be completed.')} (${e?.status === 0 ? 'no connection' : e?.status ? `HTTP ${e.status}` : e?.name || 'error'})`;
      console.warn('SSO code exchange failed', e?.status, e?.error?.error || e?.message);
    } finally {
      this.isSigningIn = false;
    }
  }

  async submit() {
    if (this.pendingOidcCode) return this.submitOidcSecondFactor();
    if (!this.passwordLoginEnabled || this.signInOptionsUnavailable) return;
    this.error = '';
    this.isSigningIn = true;
    try {
      const didLogin = await this.auth.login(this.username, this.password, this.requires2FA ? this.totpToken : undefined);
      if (!didLogin) {
        this.error = uiText('auth.username_or_password_is_incorrect');
        return;
      }
      this.finishLogin();
    } catch (e: any) {
      if (e?.error?.code === 'PASSWORD_LOGIN_DISABLED') {
        this.passwordLoginEnabled = false;
        this.requires2FA = false;
        this.password = this.totpToken = '';
        this.error = e.error.error;
      } else if (e?.requires2FA) {
        this.requires2FA = true;
      } else if (e?.status === 0) {
        this.error = uiText('login.could_not_connect_to_your_server_check_your_connection_server_add');
      } else if (e?.name === 'TimeoutError' || e?.status === 408) {
        this.error = uiText('login.the_sign_in_request_timed_out_please_try_again');
      } else if (e?.status === 429) {
        this.error = e?.error?.error || 'Too many sign-in attempts. Please try again later.';
      } else if (e?.status >= 500) {
        this.error = uiText('login.your_server_is_temporarily_unavailable_please_try_again_later');
      } else {
        this.error = e?.error?.error || 'Could not sign in.';
      }
    } finally {
      this.isSigningIn = false;
    }
  }

  private async submitOidcSecondFactor() {
    this.error = '';
    this.isSigningIn = true;
    try {
      await this.auth.exchangeOidcCode(this.pendingOidcCode, this.totpToken);
      this.pendingOidcCode = '';
      this.finishLogin();
    } catch (e: any) {
      if (e?.status === 400 || e?.status === 403) {
        // The SSO code expired (60 s) or the account was disabled: start over.
        this.pendingOidcCode = '';
        this.requires2FA = false;
      }
      this.totpToken = '';
      this.error = e?.error?.error || uiText('login.single_sign_on_could_not_be_completed_please_try_again');
    } finally {
      this.isSigningIn = false;
    }
  }

  signInWithOidc() {
    this.auth.startOidcLogin(this.oauthRequest);
  }

  private finishLogin() {
    if (this.oauthRequest) {
      window.location.assign(`/oauth/authorize/resume?request=${encodeURIComponent(this.oauthRequest)}`);
      return;
    }
    this.router.navigateByUrl('/');
  }
}
