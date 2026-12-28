import { Button as BaseButton } from '@base-ui/react/button';
import { cva, type VariantProps } from 'class-variance-authority';
import type { ComponentProps } from 'react';
import { cn } from '@/lib/utils';

const buttonVariants = cva(
  'inline-flex min-h-12 items-center justify-center gap-2 rounded-lg px-4 py-2.5 text-sm font-semibold transition-colors cursor-pointer disabled:pointer-events-none disabled:opacity-50',
  {
    variants: {
      variant: {
        primary: 'bg-[var(--accent-brand)] text-[var(--accent-brand-ink)] hover:opacity-90',
        secondary:
          'border border-[var(--border-subtle)] bg-[var(--surface-muted)] text-[var(--ink-primary)] hover:opacity-90',
        ghost: 'text-[var(--ink-primary)] hover:bg-[var(--surface-muted)]',
      },
    },
    defaultVariants: {
      variant: 'primary',
    },
  },
);

type ButtonProps = ComponentProps<typeof BaseButton> & VariantProps<typeof buttonVariants>;

export function Button({ className, variant, type = 'button', ...props }: ButtonProps) {
  return (
    <BaseButton type={type} className={cn(buttonVariants({ variant }), className)} {...props} />
  );
}
