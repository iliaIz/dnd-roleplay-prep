import { zodResolver } from '@hookform/resolvers/zod';
import { useQueryClient } from '@tanstack/react-query';
import { Pin, Plus, Trash2, X } from 'lucide-react';
import { type KeyboardEvent, useId, useState } from 'react';
import { type Control, type FieldPath, useController, useForm } from 'react-hook-form';
import { z } from 'zod';
import {
  getGetLoreEntryQueryKey,
  getListLoreEntriesQueryKey,
  getSearchLoreQueryKey,
  useCreateLoreEntry,
  useDeleteLoreEntry,
  useUpdateLoreEntry,
} from '@/api/generated/endpoints';
import type { LoreEntry } from '@/api/generated/models';
import {
  CreateLoreEntryBody,
  createLoreEntryBodyContentDefault,
  createLoreEntryBodyPinnedDefault,
  createLoreEntryBodyTagsDefault,
  UpdateLoreEntryBody,
  updateLoreEntryBodyContentMax,
  updateLoreEntryBodyTagsItemMax,
  updateLoreEntryBodyTagsMax,
  updateLoreEntryBodyTitleMax,
  updateLoreEntryBodyTitleMin,
} from '@/api/generated/zod/index.zod';
import { ApiError } from '@/api/http-client';
import { Button } from '@/components/ui/button';
import {
  LORE_ENTRY_TYPE_LABELS,
  LORE_ENTRY_TYPES,
  normalizeTag,
  normalizeTags,
} from './lore-utils';

const schema = UpdateLoreEntryBody.extend({
  title: z
    .string()
    .trim()
    .min(updateLoreEntryBodyTitleMin, 'Введите название записи.')
    .max(updateLoreEntryBodyTitleMax, `Не более ${updateLoreEntryBodyTitleMax} символов.`),
  content: z
    .string()
    .max(updateLoreEntryBodyContentMax, `Не более ${updateLoreEntryBodyContentMax} символов.`),
  tags: z
    .array(
      z
        .string()
        .trim()
        .min(1, 'Тег не может быть пустым.')
        .max(
          updateLoreEntryBodyTagsItemMax,
          `Не более ${updateLoreEntryBodyTagsItemMax} символов.`,
        ),
    )
    .max(updateLoreEntryBodyTagsMax, `Не более ${updateLoreEntryBodyTagsMax} тегов.`),
  version: UpdateLoreEntryBody.shape.version.optional(),
});

export type LoreValues = z.infer<typeof schema>;

function formValues(entry?: LoreEntry): LoreValues {
  if (!entry) {
    return {
      entryType: 'NPC',
      title: '',
      content: createLoreEntryBodyContentDefault,
      tags: createLoreEntryBodyTagsDefault,
      pinned: createLoreEntryBodyPinnedDefault,
    };
  }
  const { entryType, title, content, tags, pinned, version } = entry;
  return { entryType, title, content, tags, pinned, version };
}

type LoreEntryFormProps =
  | { campaignId: string; entry?: undefined; onClose: () => void }
  | {
      campaignId: string;
      entry: LoreEntry;
      onClose: () => void;
      reload: () => Promise<LoreEntry | undefined>;
    };

export function LoreEntryForm(props: LoreEntryFormProps) {
  const client = useQueryClient();
  const create = useCreateLoreEntry();
  const update = useUpdateLoreEntry();
  const remove = useDeleteLoreEntry();
  const [conflict, setConflict] = useState(false);
  const [reloading, setReloading] = useState(false);
  const {
    control,
    handleSubmit,
    reset,
    setError,
    formState: { errors, isSubmitting, isDirty },
  } = useForm<LoreValues>({
    defaultValues: formValues(props.entry),
    resolver: zodResolver(schema),
    mode: 'onTouched',
  });
  const busy = isSubmitting || remove.isPending || reloading;

  function showError(error: unknown) {
    if (error instanceof ApiError) {
      if (error.status === 412 && props.entry) {
        setConflict(true);
        return;
      }
      const fields = Object.entries(error.problem?.errors ?? {});
      if (error.status === 400 && fields.length) {
        for (const [field, message] of fields) {
          const path = field.replace(/\[(\d+)\]/g, '.$1');
          const editable = /^(entryType|title|content|tags(\.\d+)?|pinned)$/.test(path);
          if (!editable) {
            setError('root.server', { message });
            continue;
          }
          const target = path.startsWith('tags') ? 'tags' : path;
          setError(target as FieldPath<LoreValues>, { message });
        }
        return;
      }
      if (error.status === 404) {
        setError('root.server', { message: 'Запись не найдена.' });
        return;
      }
    }
    setError('root.server', { message: 'Не удалось сохранить запись. Попробуйте ещё раз.' });
  }

  function invalidateLoreQueries(campaignId: string) {
    void client.invalidateQueries({ queryKey: getListLoreEntriesQueryKey(campaignId) });
    void client.invalidateQueries({ queryKey: getSearchLoreQueryKey(campaignId) });
  }

  async function save(values: LoreValues) {
    if (busy || conflict) return;
    const entry = props.entry;
    try {
      if (entry) {
        const response = await update.mutateAsync({
          campaignId: props.campaignId,
          entryId: entry.id,
          data: UpdateLoreEntryBody.parse({
            ...values,
            tags: normalizeTags(values.tags),
            version: values.version ?? entry.version,
          }),
        });
        if (response.status !== 200) return;
        client.setQueryData(getGetLoreEntryQueryKey(props.campaignId, entry.id), response);
        reset(formValues(response.data));
        invalidateLoreQueries(props.campaignId);
      } else {
        const response = await create.mutateAsync({
          campaignId: props.campaignId,
          data: CreateLoreEntryBody.parse({
            entryType: values.entryType,
            title: values.title,
            content: values.content,
            tags: normalizeTags(values.tags),
            pinned: values.pinned,
          }),
        });
        if (response.status !== 201) return;
        client.setQueryData(getGetLoreEntryQueryKey(props.campaignId, response.data.id), response);
        invalidateLoreQueries(props.campaignId);
        props.onClose();
      }
    } catch (error) {
      showError(error);
    }
  }

  async function reload() {
    if (!props.entry) return;
    setReloading(true);
    const latest = await props.reload();
    setReloading(false);
    if (!latest) {
      setError('root.server', { message: 'Не удалось загрузить запись. Попробуйте ещё раз.' });
      return;
    }
    reset(formValues(latest));
    setConflict(false);
    update.reset();
    invalidateLoreQueries(props.campaignId);
  }

  function deleteEntry() {
    const entry = props.entry;
    if (!entry || busy) return;
    const confirmed = window.confirm(
      `Удалить запись «${entry.title}»? Это действие нельзя отменить.`,
    );
    if (!confirmed) return;
    remove.mutate(
      { campaignId: props.campaignId, entryId: entry.id },
      {
        onSuccess: () => {
          client.removeQueries({ queryKey: getGetLoreEntryQueryKey(props.campaignId, entry.id) });
          invalidateLoreQueries(props.campaignId);
          props.onClose();
        },
      },
    );
  }

  return (
    <form noValidate onSubmit={handleSubmit(save)} className="space-y-5">
      <fieldset disabled={busy} className="min-w-0 space-y-5">
        <div className="grid gap-4 sm:grid-cols-2">
          <LoreEntryTypeField control={control} />
          <LoreTextField
            control={control}
            name="title"
            label="Название записи"
            placeholder="Старый маяк"
          />
        </div>
        <LoreTextField
          control={control}
          name="content"
          label="Содержание"
          placeholder="Что известно о записи…"
          multiline
        />
        <LoreTagsField control={control} />
        <LorePinnedField control={control} />
      </fieldset>

      {conflict && (
        <div
          role="alert"
          className="space-y-2 rounded-lg border border-[var(--danger)] p-4 text-sm"
        >
          <p className="font-semibold text-[var(--danger)]">Запись изменена в другом окне</p>
          <p>При загрузке актуальной версии ваши несохранённые изменения будут потеряны.</p>
          <Button variant="secondary" disabled={busy} onClick={reload}>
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
            ? 'Запись не найдена.'
            : 'Не удалось удалить запись. Попробуйте ещё раз.'}
        </p>
      )}
      <div className="flex flex-wrap items-center justify-between gap-3 border-t border-[var(--border-subtle)] pt-5">
        {props.entry ? (
          <Button
            variant="ghost"
            className="text-[var(--danger)]"
            disabled={busy || conflict}
            onClick={deleteEntry}
          >
            <Trash2 className="size-4" aria-hidden="true" />
            {remove.isPending ? 'Удаляем…' : 'Удалить запись'}
          </Button>
        ) : (
          <Button variant="ghost" disabled={busy} onClick={props.onClose}>
            Отмена
          </Button>
        )}
        {update.isSuccess && !isDirty && (
          <p role="status" className="text-sm text-[var(--success)]">
            Изменения сохранены
          </p>
        )}
        <Button type="submit" disabled={busy || conflict}>
          {isSubmitting ? 'Сохраняем…' : props.entry ? 'Сохранить запись' : 'Создать запись'}
        </Button>
      </div>
    </form>
  );
}

function LoreTextField({
  control,
  name,
  label,
  placeholder,
  multiline = false,
}: {
  control: Control<LoreValues>;
  name: 'title' | 'content';
  label: string;
  placeholder: string;
  multiline?: boolean;
}) {
  const {
    field,
    fieldState: { error },
  } = useController({ control, name });
  const id = `lore-${name}`;
  const errorId = `${id}-error`;
  const Input = multiline ? 'textarea' : 'input';
  return (
    <div className="space-y-1.5">
      <label htmlFor={id} className="block text-sm font-medium">
        {label} {name === 'title' && <span aria-hidden="true">*</span>}
      </label>
      <Input
        {...field}
        id={id}
        required={name === 'title'}
        rows={multiline ? 6 : undefined}
        className="form-control w-full rounded-lg px-3 py-2"
        aria-invalid={Boolean(error)}
        aria-describedby={error && errorId}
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

function LoreEntryTypeField({ control }: { control: Control<LoreValues> }) {
  const {
    field,
    fieldState: { error },
  } = useController({ control, name: 'entryType' });
  const id = useId();
  const errorId = `${id}-error`;
  return (
    <div className="space-y-1.5">
      <label htmlFor={id} className="block text-sm font-medium">
        Тип записи <span aria-hidden="true">*</span>
      </label>
      <select
        id={id}
        value={field.value}
        onBlur={field.onBlur}
        onChange={(event) => field.onChange(event.target.value)}
        className="form-control w-full rounded-lg px-3 py-2"
        aria-invalid={Boolean(error)}
        aria-describedby={error && errorId}
      >
        {LORE_ENTRY_TYPES.map((type) => (
          <option key={type} value={type}>
            {LORE_ENTRY_TYPE_LABELS[type]}
          </option>
        ))}
      </select>
      {error && (
        <p id={errorId} role="alert" className="text-sm text-[var(--danger)]">
          {error.message}
        </p>
      )}
    </div>
  );
}

function LoreTagsField({ control }: { control: Control<LoreValues> }) {
  const id = useId();
  const inputId = `${id}-tag`;
  const errorId = `${id}-error`;
  const [draft, setDraft] = useState('');
  const [draftError, setDraftError] = useState<string | undefined>();
  const {
    field,
    fieldState: { error },
  } = useController({ control, name: 'tags' });
  const tags = field.value;

  function addTag() {
    const tag = normalizeTag(draft);
    if (!tag) {
      setDraft('');
      return;
    }
    if (tag.length > updateLoreEntryBodyTagsItemMax) {
      setDraftError(`Не более ${updateLoreEntryBodyTagsItemMax} символов.`);
      return;
    }
    if (tags.includes(tag)) {
      setDraft('');
      setDraftError(undefined);
      return;
    }
    if (tags.length >= updateLoreEntryBodyTagsMax) {
      setDraftError(`Не более ${updateLoreEntryBodyTagsMax} тегов.`);
      return;
    }
    field.onChange([...tags, tag]);
    setDraft('');
    setDraftError(undefined);
  }

  function handleKeyDown(event: KeyboardEvent<HTMLInputElement>) {
    if (event.key === 'Enter') {
      event.preventDefault();
      addTag();
    }
  }

  const message = draftError ?? error?.message;

  return (
    <div className="space-y-2">
      <label htmlFor={inputId} className="block text-sm font-medium">
        Теги
      </label>
      {tags.length > 0 && (
        <ul className="flex flex-wrap gap-2">
          {tags.map((tag) => (
            <li
              key={tag}
              className="inline-flex items-center gap-1 rounded-full border border-[var(--border-subtle)] bg-[var(--surface-muted)] px-2.5 py-1 text-sm"
            >
              <span>{tag}</span>
              <button
                type="button"
                aria-label={`Удалить тег ${tag}`}
                className="rounded-full p-0.5 hover:bg-[var(--surface-card)]"
                onClick={() => field.onChange(tags.filter((item) => item !== tag))}
              >
                <X className="size-3.5" aria-hidden="true" />
              </button>
            </li>
          ))}
        </ul>
      )}
      <div className="flex items-center gap-2">
        <input
          id={inputId}
          value={draft}
          maxLength={updateLoreEntryBodyTagsItemMax}
          placeholder="Например, гавань"
          className="form-control min-w-0 flex-1 rounded-lg px-3 py-2"
          aria-invalid={Boolean(message)}
          aria-describedby={message ? errorId : undefined}
          onChange={(event) => {
            setDraft(event.target.value);
            setDraftError(undefined);
          }}
          onKeyDown={handleKeyDown}
        />
        <Button
          variant="secondary"
          disabled={tags.length >= updateLoreEntryBodyTagsMax}
          onClick={addTag}
        >
          <Plus className="size-4" aria-hidden="true" />
          Добавить тег
        </Button>
      </div>
      {message && (
        <p id={errorId} role="alert" className="text-sm text-[var(--danger)]">
          {message}
        </p>
      )}
    </div>
  );
}

function LorePinnedField({ control }: { control: Control<LoreValues> }) {
  const { field } = useController({ control, name: 'pinned' });
  const id = useId();
  return (
    <div className="space-y-1.5">
      <label htmlFor={id} className="flex items-center gap-2 text-sm font-medium">
        <input
          id={id}
          type="checkbox"
          checked={field.value}
          onBlur={field.onBlur}
          onChange={(event) => field.onChange(event.target.checked)}
          className="size-4"
        />
        <Pin className="size-4 text-[var(--accent-brand)]" aria-hidden="true" />
        Закрепить запись
      </label>
      <p className="text-xs text-[var(--ink-muted)]">
        Закреплённые записи показываются первыми и попадают в шпаргалку перед игрой.
      </p>
    </div>
  );
}
