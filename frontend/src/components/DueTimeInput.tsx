import { TimePicker } from './DateTimePicker';

/** 마감 시각(선택). 비우면 그날 하루 종일로 본다. 값은 "HH:mm" 또는 ''. 날짜 선택기와 같은 모양의 카드로 고른다. */
export default function DueTimeInput({
  label,
  value,
  onChange,
  disabled,
  className = '',
}: {
  label: string;
  value: string;
  onChange: (value: string) => void;
  disabled?: boolean;
  className?: string;
}) {
  return (
    <TimePicker
      label={label}
      value={value}
      onChange={onChange}
      disabled={disabled}
      placeholder="시간 (선택)"
      hint="비우면 그날 하루 종일 · 24시간제"
      className={className}
    />
  );
}
