import { Plus, X } from 'lucide-react';
import { useId } from 'react';
import { type Control, type FieldError, get, useController } from 'react-hook-form';
import {
  updateCharacterBodyCoreIdentityAntiPatternsItemMax,
  updateCharacterBodyCoreIdentityAntiPatternsMax,
  updateCharacterBodyCoreIdentityFearsItemMax,
  updateCharacterBodyCoreIdentityFearsMax,
  updateCharacterBodyCoreIdentityPrinciplesItemMax,
  updateCharacterBodyCoreIdentityPrinciplesMax,
  updateCharacterBodySessionStateActiveHooksItemMax,
  updateCharacterBodySessionStateActiveHooksMax,
  updateCharacterBodyVoiceProfileFavoritePhrasesItemMax,
  updateCharacterBodyVoiceProfileFavoritePhrasesMax,
  updateCharacterBodyVoiceProfilePhysicalHabitsItemMax,
  updateCharacterBodyVoiceProfilePhysicalHabitsMax,
  updateCharacterBodyVoiceProfileVerbalTicsItemMax,
  updateCharacterBodyVoiceProfileVerbalTicsMax,
} from '@/api/generated/zod/index.zod';
import { Button } from '@/components/ui/button';
import type { CharacterFormValues, StringListPath } from './character-utils';

type ListConfig = {
  heading: string;
  item: string;
  add: string;
  placeholder: string;
  maxItems: number;
  itemMax: number;
};

const configs: Record<StringListPath, ListConfig> = {
  'coreIdentity.principles': {
    heading: 'Принципы',
    item: 'Принцип',
    add: 'Добавить принцип',
    placeholder: 'Никогда не бросаю своих',
    maxItems: updateCharacterBodyCoreIdentityPrinciplesMax,
    itemMax: updateCharacterBodyCoreIdentityPrinciplesItemMax,
  },
  'coreIdentity.fears': {
    heading: 'Страхи',
    item: 'Страх',
    add: 'Добавить страх',
    placeholder: 'Остаться в одиночестве',
    maxItems: updateCharacterBodyCoreIdentityFearsMax,
    itemMax: updateCharacterBodyCoreIdentityFearsItemMax,
  },
  'coreIdentity.antiPatterns': {
    heading: 'Антипаттерны',
    item: 'Антипаттерн',
    add: 'Добавить антипаттерн',
    placeholder: 'Беру всё под контроль',
    maxItems: updateCharacterBodyCoreIdentityAntiPatternsMax,
    itemMax: updateCharacterBodyCoreIdentityAntiPatternsItemMax,
  },
  'voiceProfile.favoritePhrases': {
    heading: 'Любимые фразы',
    item: 'Фраза',
    add: 'Добавить фразу',
    placeholder: '«Утро вечера мудренее»',
    maxItems: updateCharacterBodyVoiceProfileFavoritePhrasesMax,
    itemMax: updateCharacterBodyVoiceProfileFavoritePhrasesItemMax,
  },
  'voiceProfile.verbalTics': {
    heading: 'Речевые тики',
    item: 'Речевой тик',
    add: 'Добавить речевой тик',
    placeholder: 'Хм-м…',
    maxItems: updateCharacterBodyVoiceProfileVerbalTicsMax,
    itemMax: updateCharacterBodyVoiceProfileVerbalTicsItemMax,
  },
  'voiceProfile.physicalHabits': {
    heading: 'Физические привычки',
    item: 'Привычка',
    add: 'Добавить привычку',
    placeholder: 'Потираю подбородок',
    maxItems: updateCharacterBodyVoiceProfilePhysicalHabitsMax,
    itemMax: updateCharacterBodyVoiceProfilePhysicalHabitsItemMax,
  },
  'sessionState.activeHooks': {
    heading: 'Активные крючки',
    item: 'Крючок',
    add: 'Добавить крючок',
    placeholder: 'Долг перед гильдией',
    maxItems: updateCharacterBodySessionStateActiveHooksMax,
    itemMax: updateCharacterBodySessionStateActiveHooksItemMax,
  },
};

type ListErrors = FieldError & { [index: number]: FieldError | undefined };

export function StringListField({
  control,
  name,
}: {
  control: Control<CharacterFormValues>;
  name: StringListPath;
}) {
  const id = useId();
  const {
    field,
    formState: { errors },
  } = useController<CharacterFormValues, StringListPath>({ control, name });
  const items = field.value;
  const error = get(errors, name) as ListErrors | undefined;
  const { heading, item, add, placeholder, maxItems, itemMax } = configs[name];

  return (
    <fieldset className="min-w-0 space-y-2">
      <legend className="mb-2 text-sm font-medium">{heading}</legend>
      {items.map((value, index) => {
        const inputId = `${id}-${index}`;
        const message = error?.[index]?.message;
        return (
          <div key={inputId}>
            <div className="flex items-center gap-1">
              <input
                aria-label={`${item} ${index + 1}`}
                aria-invalid={Boolean(message)}
                aria-describedby={message ? inputId : undefined}
                className="form-control min-w-0 flex-1 rounded-lg px-3 py-2"
                ref={index === 0 ? field.ref : undefined}
                placeholder={placeholder}
                value={value}
                onBlur={field.onBlur}
                onChange={(event) => field.onChange(items.with(index, event.target.value))}
              />
              <Button
                variant="ghost"
                className="px-3"
                aria-label={`Удалить ${item.toLowerCase()} ${index + 1}`}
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
      <div className="flex flex-wrap items-center gap-2">
        <Button
          variant="secondary"
          disabled={items.length >= maxItems}
          onClick={() => field.onChange([...items, ''])}
        >
          <Plus className="size-4" aria-hidden="true" />
          {add}
        </Button>
        <span className="text-xs text-[var(--ink-muted)]">
          {items.length}/{maxItems} · до {itemMax} символов
        </span>
      </div>
    </fieldset>
  );
}
