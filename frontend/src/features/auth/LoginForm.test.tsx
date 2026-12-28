import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { LoginForm } from './LoginForm';

describe('LoginForm', () => {
  it('shows validation error after blurred invalid input and submits valid payload', async () => {
    const user = userEvent.setup();
    const onDevLogin = vi.fn().mockResolvedValue(undefined);

    render(
      <LoginForm
        providers={{ google: false, discord: false, devLogin: true }}
        onDevLogin={onDevLogin}
        isSubmitting={false}
      />,
    );

    const usernameInput = screen.getByLabelText(/Идентификатор профиля/i);
    expect(usernameInput).toHaveAttribute('aria-invalid', 'false');

    await user.click(usernameInput);
    await user.type(usernameInput, 'a');
    await user.tab();

    expect(await screen.findByText(/Введите не менее 2 символов/i)).toBeInTheDocument();
    expect(usernameInput).toHaveAttribute('aria-invalid', 'true');

    await user.clear(usernameInput);
    await user.type(usernameInput, 'gm_alex');
    await user.click(screen.getByRole('button', { name: /Войти в dev-сессию/i }));

    expect(onDevLogin).toHaveBeenCalledWith({
      username: 'gm_alex',
      displayName: undefined,
    });
  });

  it('renders enabled OAuth2 links when configured', () => {
    render(
      <LoginForm
        providers={{ google: true, discord: true, devLogin: false }}
        onDevLogin={vi.fn()}
        isSubmitting={false}
      />,
    );

    expect(screen.getByRole('link', { name: /Продолжить через Google/i })).toHaveAttribute(
      'href',
      '/oauth2/authorization/google',
    );
    expect(screen.getByRole('link', { name: /Продолжить через Discord/i })).toHaveAttribute(
      'href',
      '/oauth2/authorization/discord',
    );
    expect(screen.queryByRole('button', { name: /Войти в dev-сессию/i })).not.toBeInTheDocument();
  });
});
