import { useEffect, useRef, useState, type CSSProperties } from 'react';
import { Alert, Button, Card, Form, Input, Typography } from 'antd';
import { useNavigate } from 'react-router-dom';
import { useAuth } from '@shared/auth/AuthContext';
import { markJustLoggedIn } from '@shared/lib/loginTransition';
import { VersionSwitcher } from '@shared/index';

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

const HERO_PHRASES = [
  'A new era of human-AI collaboration',
  'Where humans and AI build together',
  'Intelligent flows, human control',
  'Develop smarter with AI at your side',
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
  const navigate = useNavigate();
  const { user, login } = useAuth();
  const [error, setError] = useState<string | null>(null);
  const typedText = useTypingAnimation(HERO_PHRASES);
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
      setError(err instanceof Error ? err.message : 'Login failed');
    }
  };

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
        {/* Переключатель версии UI: фиксированный угол, доступен до логина. */}
        <div style={{ position: 'absolute', top: 16, right: 16, zIndex: 10 }}>
          <VersionSwitcher />
        </div>
        <div className="login-card">
          <div className="brand">
            <div className="brand-row">
              <div className="brand-mark" ref={brandMarkRef}>HG</div>
              <Title level={2} style={{ margin: 0 }}>SDLC Platform</Title>
            </div>
            <Text type="secondary">Managed flow execution for Git-based engineering work</Text>
          </div>
          <Card>
            <Form layout="vertical" onFinish={handleFinish}>
              <Form.Item
                label="Username"
                name="username"
                rules={[{ required: true, message: 'Enter username' }]}
              >
                <Input placeholder="admin" />
              </Form.Item>
              <Form.Item
                label="Password"
                name="password"
                rules={[{ required: true, message: 'Enter password' }]}
              >
                <Input.Password placeholder="admin" />
              </Form.Item>
              {error && <Alert type="error" message={error} style={{ marginBottom: 12 }} />}
              <Button htmlType="submit" block>
                Sign in
              </Button>
            </Form>
          </Card>
        </div>
        <div className="login-bg">
          <div className="login-grid"></div>
          <div className="login-hero">
            <p className="login-hero-kicker">Human Guided Development</p>
            <h1 className="login-hero-title">
              <span className="login-hero-typing">{typedText}</span>
              <span className="login-hero-cursor" aria-hidden />
            </h1>
            <p className="login-hero-subtext">
              Controlled AI runtime with versioned flows, transparent execution, and human approval gates.
            </p>
            <div className="login-hero-points" aria-hidden>
              <span className="login-hero-point">Controlled runtime</span>
              <span className="login-hero-point">Versioned flows</span>
              <span className="login-hero-point">Human approval</span>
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
