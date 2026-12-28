import { Plus, X } from 'lucide-react';
import { useId } from 'react';
import { type Control, useController } from 'react-hook-form';
import {
  updateCampaignBodyWorldLawsLawsMax,
  updateCampaignBodyWorldLawsTaboosMax,
} from '@/api/generated/zod/index.zod';
import { Button } from '@/components/ui/button';
import type { CampaignValues } from './CampaignForm';

const lists = {
  laws: {
    heading: 'Законы',
    label: 'Закон',
    add: 'Добавить закон',
    max: updateCampaignBodyWorldLawsLawsMax,
  },
  taboos: {
    heading: 'Табу',
    label: 'Табу',
    add: 'Добавить табу',
    max: updateCampaignBodyWorldLawsTaboosMax,
  },
};

export function WorldLawList({
  control,
  name,
}: {
  control: Control<CampaignValues>;
  name: keyof typeof lists;
}) {
  const id = useId();
  const {
    field,
    formState: { errors },
  } = useController({ control, name: `worldLaws.${name}` });
  const items = field.value;
  const error = errors.worldLaws?.[name];
  const { heading, label, add, max } = lists[name];

  return (
    <fieldset className="min-w-0 space-y-2">
      <legend className="mb-2 text-sm font-medium">{heading}</legend>
      {items.map((item, index) => {
        const inputId = `${id}-${index}`;
        const message = error?.[index]?.message;
        return (
          <div key={inputId}>
            <div className="flex items-center gap-1">
              <input
                aria-label={`${label} ${index + 1}`}
                aria-invalid={Boolean(message)}
                aria-describedby={message ? inputId : undefined}
                className="form-control min-w-0 flex-1 rounded-lg px-3 py-2"
                ref={index === 0 ? field.ref : undefined}
                value={item}
                onBlur={field.onBlur}
                onChange={(event) => field.onChange(items.with(index, event.target.value))}
              />
              <Button
                variant="ghost"
                className="px-3"
                aria-label={`Удалить ${label.toLowerCase()} ${index + 1}`}
                onClick={() => field.onChange(items.filter((_, i) => i !== index))}
              >
                <X className="size-5" aria-hidden="true" />
              </Button>
            </div>
            {message && (
              <p id={inputId} role="alert" className="text-sm text-[var(--danger)]">
                {message}
              </p>
            )}
          </div>
        );
      })}
      {error?.message && (
        <p role="alert" className="text-sm text-[var(--danger)]">
          {error.message}
        </p>
      )}
      <Button
        variant="secondary"
        disabled={items.length >= max}
        onClick={() => field.onChange([...items, ''])}
      >
        <Plus className="size-4" aria-hidden="true" />
        {add}
      </Button>
    </fieldset>
  );
}
