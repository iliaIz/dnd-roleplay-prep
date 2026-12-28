import { zodResolver } from '@hookform/resolvers/zod';
import { useQueryClient } from '@tanstack/react-query';
import { useNavigate } from '@tanstack/react-router';
import { Trash2 } from 'lucide-react';
import { useState } from 'react';
import { type Control, type FieldPath, useController, useForm } from 'react-hook-form';
import { z } from 'zod';
import {
  getGetCampaignQueryKey,
  getListCampaignsQueryKey,
  useCreateCampaign,
  useDeleteCampaign,
  useUpdateCampaign,
} from '@/api/generated/endpoints';
import type { Campaign } from '@/api/generated/models';
import {
  CreateCampaignBody,
  createCampaignBodyToneDefault,
  createCampaignBodyWorldLawsDefault,
  UpdateCampaignBody,
} from '@/api/generated/zod/index.zod';
import { ApiError } from '@/api/http-client';
import { Button } from '@/components/ui/button';
import { WorldLawList } from './WorldLawList';

const schema = UpdateCampaignBody.extend({
  title: z.string().trim().pipe(UpdateCampaignBody.shape.title),
  version: UpdateCampaignBody.shape.version.optional(),
});

export type CampaignValues = z.infer<typeof schema>;

function formValues(campaign?: Campaign): CampaignValues {
  if (!campaign) {
    return {
      title: '',
      tone: createCampaignBodyToneDefault,
      worldLaws: createCampaignBodyWorldLawsDefault,
    };
  }
  const { title, tone, worldLaws, version } = campaign;
  return { title, tone, worldLaws, version };
}

type CampaignFormProps =
  | { campaign?: undefined; onCancel: () => void }
  | { campaign: Campaign; reload: () => Promise<Campaign | undefined> };

export function CampaignForm(props: CampaignFormProps) {
  const client = useQueryClient();
  const navigate = useNavigate();
  const create = useCreateCampaign();
  const update = useUpdateCampaign();
  const remove = useDeleteCampaign();
  const [conflict, setConflict] = useState(false);
  const [reloading, setReloading] = useState(false);
  const {
    control,
    handleSubmit,
    reset,
    setError,
    formState: { errors, isSubmitting, isDirty },
  } = useForm({
    defaultValues: formValues(props.campaign),
    resolver: zodResolver(schema, {
      error: (issue) => {
        if (issue.code === 'too_small') return 'Введите название кампании.';
        if (issue.code === 'too_big') return `Не более ${issue.maximum} символов.`;
        return 'Проверьте значение.';
      },
    }),
    mode: 'onTouched',
  });
  const busy = isSubmitting || remove.isPending || reloading;

  function showError(error: unknown) {
    if (error instanceof ApiError) {
      if (error.status === 412 && props.campaign) {
        setConflict(true);
        return;
      }
      const fields = Object.entries(error.problem?.errors ?? {});
      if (error.status === 400 && fields.length) {
        for (const [field, message] of fields) {
          const path = field.replace(/\[(\d+)\]/g, '.$1');
          const editable = /^(title|tone|worldLaws\.(atmosphere|(laws|taboos)(\.\d+)?))$/.test(
            path,
          );
          setError(editable ? (path as FieldPath<CampaignValues>) : 'root.server', { message });
        }
        return;
      }
      if (error.status === 404) {
        setError('root.server', { message: 'Кампания не найдена.' });
        return;
      }
    }
    setError('root.server', { message: 'Не удалось сохранить кампанию. Попробуйте ещё раз.' });
  }

  async function save(values: CampaignValues) {
    if (busy || conflict) return;
    try {
      if (props.campaign) {
        const campaignId = props.campaign.id;
        const response = await update.mutateAsync({
          campaignId,
          data: UpdateCampaignBody.parse(values),
        });
        if (response.status !== 200) return;
        client.setQueryData(getGetCampaignQueryKey(campaignId), response);
        reset(formValues(response.data));
        void client.invalidateQueries({ queryKey: getListCampaignsQueryKey() });
      } else {
        const response = await create.mutateAsync({ data: CreateCampaignBody.parse(values) });
        if (response.status !== 201) return;
        void client.invalidateQueries({
          queryKey: getListCampaignsQueryKey(),
          refetchType: 'none',
        });
        await navigate({ to: '/campaigns/$campaignId', params: { campaignId: response.data.id } });
      }
    } catch (error) {
      showError(error);
    }
  }

  async function reload() {
    if (!props.campaign) return;
    setReloading(true);
    const latest = await props.reload();
    setReloading(false);
    if (!latest) {
      setError('root.server', { message: 'Не удалось загрузить кампанию. Попробуйте ещё раз.' });
      return;
    }
    reset(formValues(latest));
    setConflict(false);
    update.reset();
    void client.invalidateQueries({ queryKey: getListCampaignsQueryKey() });
  }

  function deleteCampaign() {
    if (!props.campaign || busy) return;
    const { id, title } = props.campaign;
    if (
      !window.confirm(
        `Удалить кампанию «${title}»? Весь её лор и персонажи будут удалены без возможности восстановления.`,
      )
    )
      return;
    remove.mutate(
      { campaignId: id },
      {
        onSuccess: async () => {
          client.removeQueries({ queryKey: getGetCampaignQueryKey(id) });
          void client.invalidateQueries({ queryKey: getListCampaignsQueryKey() });
          await navigate({ to: '/campaigns', replace: true });
        },
      },
    );
  }

  return (
    <form noValidate onSubmit={handleSubmit(save)} className="space-y-5">
      <fieldset disabled={busy} className="min-w-0 space-y-5">
        <div className="grid gap-4 sm:grid-cols-2">
          <CampaignField
            control={control}
            name="title"
            label="Название"
            placeholder="Острова вечного тумана"
          />
          <CampaignField control={control} name="tone" label="Тон" placeholder="Мрачная сказка" />
        </div>

        <h2 className="border-t border-[var(--border-subtle)] pt-5 font-semibold">Законы мира</h2>
        <CampaignField
          control={control}
          name="worldLaws.atmosphere"
          label="Атмосфера"
          placeholder="Ночью сквозь туман слышен звон затонувших колоколов."
        />
        <div className="grid gap-4 sm:grid-cols-2">
          <WorldLawList control={control} name="laws" />
          <WorldLawList control={control} name="taboos" />
        </div>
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
            ? 'Кампания не найдена.'
            : 'Не удалось удалить кампанию. Попробуйте ещё раз.'}
        </p>
      )}
      <div className="flex flex-wrap items-center justify-between gap-3 border-t border-[var(--border-subtle)] pt-5">
        {props.campaign ? (
          <Button
            variant="ghost"
            className="text-[var(--danger)]"
            disabled={busy || conflict}
            onClick={deleteCampaign}
          >
            <Trash2 className="size-4" aria-hidden="true" />
            {remove.isPending ? 'Удаляем…' : 'Удалить кампанию'}
          </Button>
        ) : (
          <Button variant="ghost" disabled={busy} onClick={props.onCancel}>
            Отмена
          </Button>
        )}
        {update.isSuccess && !isDirty && (
          <p role="status" className="text-sm text-[var(--success)]">
            Изменения сохранены
          </p>
        )}
        <Button type="submit" disabled={busy || conflict}>
          {isSubmitting
            ? 'Сохраняем…'
            : props.campaign
              ? 'Сохранить изменения'
              : 'Создать кампанию'}
        </Button>
      </div>
    </form>
  );
}

function CampaignField({
  control,
  name,
  label,
  placeholder,
}: {
  control: Control<CampaignValues>;
  name: 'title' | 'tone' | 'worldLaws.atmosphere';
  label: string;
  placeholder: string;
}) {
  const {
    field,
    fieldState: { error },
  } = useController({ control, name });
  const id = `campaign-${name}`;
  const errorId = `${id}-error`;
  const Input = name === 'worldLaws.atmosphere' ? 'textarea' : 'input';
  return (
    <div className="space-y-1.5">
      <label htmlFor={id} className="block text-sm font-medium">
        {label} {name === 'title' && <span aria-hidden="true">*</span>}
      </label>
      <Input
        {...field}
        id={id}
        required={name === 'title'}
        rows={name === 'worldLaws.atmosphere' ? 3 : undefined}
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
