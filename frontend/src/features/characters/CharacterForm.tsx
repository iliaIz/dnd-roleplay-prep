import { zodResolver } from '@hookform/resolvers/zod';
import { useQueryClient } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import { Trash2 } from 'lucide-react';
import { useState } from 'react';
import { type Control, type FieldPath, useController, useForm } from 'react-hook-form';
import {
  getGetCharacterQueryKey,
  getListCharactersQueryKey,
  useDeleteCharacter,
  useUpdateCharacter,
} from '@/api/generated/endpoints';
import type { Character } from '@/api/generated/models';
import { ApiError } from '@/api/http-client';
import { Button } from '@/components/ui/button';
import {
  type CharacterFormValues,
  characterSchema,
  formValues,
  toUpdateCharacterPayload,
} from './character-utils';
import { StringListField } from './StringListField';

type TextFieldName =
  | 'name'
  | 'archetype'
  | 'coreIdentity.goal'
  | 'coreIdentity.wound'
  | 'voiceProfile.pace'
  | 'sessionState.emotionalTone';

const editableField =
  /^(name|archetype|coreIdentity\.(goal|wound|(principles|fears|antiPatterns)(\.\d+)?)|voiceProfile\.(pace|(favoritePhrases|verbalTics|physicalHabits)(\.\d+)?)|sessionState\.(emotionalTone|activeHooks(\.\d+)?))$/;

export function CharacterForm({
  character,
  reload,
}: {
  character: Character;
  reload: () => Promise<Character | undefined>;
}) {
  const client = useQueryClient();
  const navigate = useNavigate();
  const update = useUpdateCharacter();
  const remove = useDeleteCharacter();
  const [conflict, setConflict] = useState<{ currentVersion?: number } | null>(null);
  const [reloading, setReloading] = useState(false);
  const {
    control,
    handleSubmit,
    reset,
    setError,
    formState: { errors, isSubmitting, isDirty },
  } = useForm<CharacterFormValues>({
    defaultValues: formValues(character),
    resolver: zodResolver(characterSchema),
    mode: 'onTouched',
  });
  const busy = isSubmitting || remove.isPending || reloading;

  function showError(error: unknown) {
    if (error instanceof ApiError) {
      if (error.status === 412) {
        setConflict({ currentVersion: error.problem?.currentVersion });
        return;
      }
      const fields = Object.entries(error.problem?.errors ?? {});
      if (error.status === 400 && fields.length) {
        for (const [field, message] of fields) {
          const path = field.replace(/\[(\d+)\]/g, '.$1');
          if (editableField.test(path)) {
            setError(path as FieldPath<CharacterFormValues>, { message });
          } else {
            setError('root.server', { message });
          }
        }
        return;
      }
      if (error.status === 404) {
        setError('root.server', { message: 'Персонаж не найден.' });
        return;
      }
    }
    setError('root.server', { message: 'Не удалось сохранить персонажа. Попробуйте ещё раз.' });
  }

  async function save(values: CharacterFormValues) {
    if (busy || conflict) return;
    try {
      const response = await update.mutateAsync({
        campaignId: character.campaignId,
        characterId: character.id,
        data: toUpdateCharacterPayload(values),
      });
      if (response.status !== 200) return;
      client.setQueryData(getGetCharacterQueryKey(character.campaignId, character.id), response);
      reset(formValues(response.data));
      void client.invalidateQueries({
        queryKey: getListCharactersQueryKey(character.campaignId),
      });
    } catch (error) {
      showError(error);
    }
  }

  async function reloadCharacter() {
    setReloading(true);
    const latest = await reload();
    setReloading(false);
    if (!latest) {
      setError('root.server', { message: 'Не удалось загрузить персонажа. Попробуйте ещё раз.' });
      return;
    }
    reset(formValues(latest));
    setConflict(null);
    update.reset();
    void client.invalidateQueries({ queryKey: getListCharactersQueryKey(latest.campaignId) });
  }

  function deleteCharacter() {
    if (busy) return;
    if (!window.confirm(`Удалить персонажа «${character.name}»? Это действие нельзя отменить.`)) {
      return;
    }
    remove.mutate(
      { campaignId: character.campaignId, characterId: character.id },
      {
        onSuccess: async () => {
          client.removeQueries({
            queryKey: getGetCharacterQueryKey(character.campaignId, character.id),
          });
          void client.invalidateQueries({
            queryKey: getListCharactersQueryKey(character.campaignId),
          });
          await navigate({
            to: '/campaigns/$campaignId',
            params: { campaignId: character.campaignId },
            replace: true,
          });
        },
      },
    );
  }

  return (
    <form noValidate onSubmit={handleSubmit(save)} className="space-y-6">
      <fieldset disabled={busy} className="min-w-0 space-y-6">
        <div className="grid gap-4 sm:grid-cols-2">
          <CharacterTextField
            control={control}
            name="name"
            label="Имя персонажа"
            placeholder="Мара Ветрова"
            required
          />
          <CharacterTextField
            control={control}
            name="archetype"
            label="Архетип"
            placeholder="Наёмница с принципами"
          />
        </div>

        <section aria-labelledby="character-core-identity" className="space-y-4">
          <h2
            id="character-core-identity"
            className="border-t border-[var(--border-subtle)] pt-5 font-semibold"
          >
            Ядро личности
          </h2>
          <div className="grid gap-4 sm:grid-cols-2">
            <CharacterTextField
              control={control}
              name="coreIdentity.goal"
              label="Цель"
              placeholder="Чего персонаж хочет больше всего?"
              multiline
            />
            <CharacterTextField
              control={control}
              name="coreIdentity.wound"
              label="Рана"
              placeholder="Что его задевает и чего он избегает?"
              multiline
            />
          </div>
          <div className="grid gap-5 lg:grid-cols-3">
            <StringListField control={control} name="coreIdentity.principles" />
            <StringListField control={control} name="coreIdentity.fears" />
            <StringListField control={control} name="coreIdentity.antiPatterns" />
          </div>
        </section>

        <section aria-labelledby="character-voice-profile" className="space-y-4">
          <h2
            id="character-voice-profile"
            className="border-t border-[var(--border-subtle)] pt-5 font-semibold"
          >
            Голос персонажа
          </h2>
          <CharacterTextField
            control={control}
            name="voiceProfile.pace"
            label="Темп и манера речи"
            placeholder="Говорит неспешно, низким голосом, любит паузы."
            multiline
          />
          <div className="grid gap-5 lg:grid-cols-3">
            <StringListField control={control} name="voiceProfile.favoritePhrases" />
            <StringListField control={control} name="voiceProfile.verbalTics" />
            <StringListField control={control} name="voiceProfile.physicalHabits" />
          </div>
        </section>

        <section aria-labelledby="character-session-state" className="space-y-4">
          <h2
            id="character-session-state"
            className="border-t border-[var(--border-subtle)] pt-5 font-semibold"
          >
            Состояние сессии
          </h2>
          <CharacterTextField
            control={control}
            name="sessionState.emotionalTone"
            label="Эмоциональный тон"
            placeholder="Настороженно, но с надеждой."
            multiline
          />
          <StringListField control={control} name="sessionState.activeHooks" />
        </section>
      </fieldset>

      {conflict && (
        <div
          role="alert"
          className="space-y-2 rounded-lg border border-[var(--danger)] p-4 text-sm"
        >
          <p className="font-semibold text-[var(--danger)]">Запись изменена в другом окне</p>
          <p>
            {conflict.currentVersion !== undefined &&
              `На сервере сохранена версия ${conflict.currentVersion}. `}
            При загрузке актуальной версии ваши несохранённые изменения будут потеряны.
          </p>
          <Button variant="secondary" disabled={busy} onClick={reloadCharacter}>
            {reloading ? 'Загружаем…' : 'Загрузить актуальную версию'}
          </Button>
        </div>
      )}
      {errors.root?.server && (
        <p role="alert" className="text-sm text-[var(--danger)]">
          {errors.root.server.message}
        </p>
      )}
      {remove.isError && (
        <p role="alert" className="text-sm text-[var(--danger)]">
          {remove.error instanceof ApiError && remove.error.status === 404
            ? 'Персонаж не найден.'
            : 'Не удалось удалить персонажа. Попробуйте ещё раз.'}
        </p>
      )}
      <div className="flex flex-wrap items-center justify-between gap-3 border-t border-[var(--border-subtle)] pt-5">
        <Button
          variant="ghost"
          className="text-[var(--danger)]"
          disabled={busy || Boolean(conflict)}
          onClick={deleteCharacter}
        >
          <Trash2 className="size-4" aria-hidden="true" />
          {remove.isPending ? 'Удаляем…' : 'Удалить персонажа'}
        </Button>
        {update.isSuccess && !isDirty && (
          <p role="status" className="text-sm text-[var(--success)]">
            Изменения сохранены
          </p>
        )}
        <Button type="submit" disabled={busy || Boolean(conflict)}>
          {isSubmitting ? 'Сохраняем…' : 'Сохранить персонажа'}
        </Button>
      </div>
    </form>
  );
}

function CharacterTextField({
  control,
  name,
  label,
  placeholder,
  multiline = false,
  required = false,
}: {
  control: Control<CharacterFormValues>;
  name: TextFieldName;
  label: string;
  placeholder: string;
  multiline?: boolean;
  required?: boolean;
}) {
  const {
    field,
    fieldState: { error },
  } = useController<CharacterFormValues, TextFieldName>({ control, name });
  const id = `character-${name.replace(/\./g, '-')}`;
  const errorId = `${id}-error`;
  const Input = multiline ? 'textarea' : 'input';
  return (
    <div className="space-y-1.5">
      <label htmlFor={id} className="block text-sm font-medium">
        {label} {required && <span aria-hidden="true">*</span>}
      </label>
      <Input
        {...field}
        id={id}
        required={required}
        rows={multiline ? 3 : undefined}
        className="form-control w-full rounded-lg px-3 py-2"
        aria-invalid={Boolean(error)}
        aria-describedby={error ? errorId : undefined}
        placeholder={placeholder}
      />
      {error && (
        <p id={errorId} role="alert" className="text-sm text-[var(--danger)]">
          {error.message}
        </p>
      )}
    </div>
  );
}
