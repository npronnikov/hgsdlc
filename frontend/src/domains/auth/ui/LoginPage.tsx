import { ConnectionSettings } from '@shared/platform/ConnectionSettings';
import { server } from '@shared/platform/connection';
import { host } from '@shared/platform/host';
import { useEffect, useMemo, useRef, useState, type CSSProperties } from 'react';
import { Alert, Button, Card, Form, Input, Spin, Typography } from 'antd';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useAuth } from '@shared/auth/AuthContext';
import { beginOidcLogin, isOidcRedirectInFlight } from '@shared/auth/oidc';
import { markJustLoggedIn } from '@shared/lib/loginTransition';

const { Title, Text } = Typography;

// Target position of brand-mark inside the collapsed AppShell sidebar.
// hg-sider padding: 10px; brand section padding-top: 8px;
// brand-mark centered in (72 - 20) = 52px → left: 10 + (52-40)/2 = 16px
const BRAND_TARGET_X = 16;
const BRAND_TARGET_Y = 18;

/**
 * Порт frontend/src/pages/Login.jsx. Форма username/password, вызов login() из
 * @shared/auth, успех -> редирект /overview. Тексты, плейсхолдеры, label, сообщения
 * об ошибках и кнопка сохранены дословно из источника. Анимация печати hero-фраз
 * и бренд-fly-анимация (переход в сайдбар) перенесены без изменения логики.
 */

const HERO_PHRASE_KEYS = [
  'login.heroPhrase1',
  'login.heroPhrase2',
  'login.heroPhrase3',
  'login.heroPhrase4',
] as const;

type AnimPhase = 'idle' | 'fade-out' | 'fly';

function useTypingAnimation(
  phrases: readonly string[],
  typeDelay = 120,
  deleteDelay = 60,
  pauseAfterType = 1200,
  pauseBeforeNext = 400,
): string {
  const [phraseIndex, setPhraseIndex] = useState(0);
  const [charIndex, setCharIndex] = useState(0);
  const [isDeleting, setIsDeleting] = useState(false);
  const timeoutRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    const currentPhrase = phrases[phraseIndex];
    if (currentPhrase === undefined) return;

    const schedule = (delay: number): void => {
      timeoutRef.current = setTimeout(() => {
        if (isDeleting) {
          setCharIndex((prev) => {
            if (prev <= 0) {
              setIsDeleting(false);
              setPhraseIndex((pi) => (pi + 1) % phrases.length);
              return 0;
            }
            return prev - 1;
          });
        } else {
          setCharIndex((prev) => {
            if (prev >= currentPhrase.length) {
              setIsDeleting(true);
              return prev;
            }
            return prev + 1;
          });
        }
      }, delay);
    };

    if (isDeleting && charIndex === 0) {
      schedule(pauseBeforeNext);
    } else if (!isDeleting && charIndex === currentPhrase.length) {
      schedule(pauseAfterType);
    } else {
      schedule(isDeleting ? deleteDelay : typeDelay);
    }

    return () => {
      if (timeoutRef.current) clearTimeout(timeoutRef.current);
    };
  }, [phraseIndex, charIndex, isDeleting, phrases, typeDelay, deleteDelay, pauseAfterType, pauseBeforeNext]);

  const current = phrases[phraseIndex];
  return current === undefined ? '' : current.slice(0, charIndex);
}

interface LoginFormValues {
  username: string;
  password: string;
}

interface FlyRect {
  top: number;
  left: number;
}

export function LoginPage(): JSX.Element {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [settingsOpen, setSettingsOpen] = useState(false);
  const { user, login, oidc } = useAuth();
  const [error, setError] = useState<string | null>(null);
  const heroPhrases = useMemo(
    () => HERO_PHRASE_KEYS.map((key) => t(key)),
    [t],
  );
  const typedText = useTypingAnimation(heroPhrases);
  const brandMarkRef = useRef<HTMLDivElement | null>(null);
  const [animPhase, setAnimPhase] = useState<AnimPhase>('idle');
  const [flyRect, setFlyRect] = useState<FlyRect | null>(null);
  const animatingRef = useRef(false);

  useEffect(() => {
    if (user && !animatingRef.current) {
      navigate('/overview', { replace: true });
    }
  }, [user, navigate]);

  const handleFinish = async (values: LoginFormValues): Promise<void> => {
    setError(null);
    try {
      await login(values.username, values.password);

      animatingRef.current = true;
      const rect = brandMarkRef.current?.getBoundingClientRect() ?? null;
      setFlyRect(rect);
      setAnimPhase('fade-out');

      requestAnimationFrame(() => {
        requestAnimationFrame(() => {
          setAnimPhase('fly');
        });
      });

      setTimeout(() => {
        markJustLoggedIn();
        navigate('/overview', { replace: true });
      }, 1100);
    } catch (err) {
      animatingRef.current = false;
      setError(err instanceof Error ? err.message : t('login.loginFailed'));
    }
  };

  // OIDC: redirect на Keycloak (PKCE); сюда возвращаемся только через /login/callback.
  const handleOidcLogin = async (): Promise<void> => {
    setError(null);
    try {
      await beginOidcLogin();
    } catch (err) {
      setError(err instanceof Error ? err.message : t('login.oidcStartFailed'));
    }
  };

  // SSO-режим: редирект на форму авторизации IdP запускаем сами — кнопка
  // остаётся только как повтор при ошибке старта. Реф-гард: повторный рендер
  // не должен перегенерировать state/verifier до ухода со страницы.
  // isOidcRedirectInFlight: страница уже уходит (вход или end_session при
  // logout) — новый redirect перехватил бы переход и сломал logout (гонка
  // auth против end_session → invalid_grant «Code not valid» на callback).
  const oidcRedirectStarted = useRef(false);
  useEffect(() => {
    if (!oidc.enabled || oidcRedirectStarted.current || isOidcRedirectInFlight()) return;
    oidcRedirectStarted.current = true;
    void handleOidcLogin();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [oidc.enabled]);

  const flyStyle: CSSProperties | null = flyRect
    ? {
        position: 'fixed',
        zIndex: 9999,
        top: flyRect.top,
        left: flyRect.left,
        width: 40,
        height: 40,
        pointerEvents: 'none',
        transform: animPhase === 'fly'
          ? `translate(${BRAND_TARGET_X - flyRect.left}px, ${BRAND_TARGET_Y - flyRect.top}px)`
          : 'translate(0, 0)',
        transition: animPhase === 'fly'
          ? 'transform 0.9s cubic-bezier(0.4, 0, 0.2, 1)'
          : 'none',
      }
    : null;

  return (
    <>
      <div className={`login-shell${animPhase !== 'idle' ? ' login-exiting' : ''}`}>
        <div className="login-card">
          <div className="brand">
            <div className="brand-row">
              <div className="brand-mark" ref={brandMarkRef}>HG</div>
              <Title level={2} style={{ margin: 0 }}>{t('login.productTitle')}</Title>
            </div>
            <Text type="secondary">{t('login.subtitle')}</Text>
          </div>
          <Card>
            {oidc.enabled ? (
              // SSO-режим: авто-redirect на IdP уже запущен; кнопка — повтор при сбое.
              <>
                {error ? (
                  <>
                    <Alert type="error" message={error} style={{ marginBottom: 12 }} />
                    <Button block onClick={() => void handleOidcLogin()}>
                      {t('login.oidcButton')}
                    </Button>
                  </>
                ) : (
                  <div style={{ display: 'grid', placeItems: 'center', padding: '32px 0' }}>
                    <Spin />
                  </div>
                )}
              </>
            ) : oidc.loading ? (
              // Пока /api/auth/config в полёте: не мигаем формой логин/пароль
              // там, где деплой настроен на single sign-on.
              <div style={{ display: 'grid', placeItems: 'center', padding: '32px 0' }}>
                <Spin />
              </div>
            ) : (
              <Form layout="vertical" onFinish={handleFinish}>
                <Form.Item
                  label={t('login.usernameLabel')}
                  name="username"
                  rules={[{ required: true, message: t('login.usernameRequired') }]}
                >
                  <Input placeholder="admin" />
                </Form.Item>
                <Form.Item
                  label={t('login.passwordLabel')}
                  name="password"
                  rules={[{ required: true, message: t('login.passwordRequired') }]}
                >
                  <Input.Password placeholder="admin" />
                </Form.Item>
                {error && <Alert type="error" message={error} style={{ marginBottom: 12 }} />}
                <Button htmlType="submit" block>
                  {t('login.submit')}
                </Button>
              </Form>
            )}
          </Card>
          {host.defaultServer && (
            <>
              <Button type="link" data-testid="desktop-settings" onClick={() => setSettingsOpen(true)}>
                {t('desktop.server')}
              </Button>
              <Text type="secondary" style={{ overflowWrap: 'anywhere' }}>{server}</Text>
              {settingsOpen && <ConnectionSettings onClose={() => setSettingsOpen(false)} />}
            </>
          )}
        </div>
        <div className="login-bg">
          <div className="login-grid"></div>
          <div className="login-hero">
            <p className="login-hero-kicker">{t('login.heroKicker')}</p>
            <h1 className="login-hero-title">
              <span className="login-hero-typing">{typedText}</span>
              <span className="login-hero-cursor" aria-hidden />
            </h1>
            <p className="login-hero-subtext">
              {t('login.heroSubtext')}
            </p>
            <div className="login-hero-points" aria-hidden>
              <span className="login-hero-point">{t('login.heroPointControlled')}</span>
              <span className="login-hero-point">{t('login.heroPointVersioned')}</span>
              <span className="login-hero-point">{t('login.heroPointApproval')}</span>
            </div>
          </div>
        </div>
      </div>
      {flyRect && animPhase !== 'idle' && flyStyle && (
        <div className="brand-mark" style={flyStyle}>HG</div>
      )}
    </>
  );
}
