// Slack은 이모지를 ":raising_hand:" 같은 코드로 돌려준다. 자주 쓰는 코드를 실제 이모지로 바꾼다.
// 표에 없는 코드(커스텀 이모지 등)는 그대로 둔다. ":paperclip:"은 SlackText에서 따로 지운다.
const EMOJI: Record<string, string> = {
  // 얼굴
  smile: '😄', smiley: '😃', grinning: '😀', grin: '😁', laughing: '😆', satisfied: '😆', joy: '😂',
  rolling_on_the_floor_laughing: '🤣', sweat_smile: '😅', slightly_smiling_face: '🙂', upside_down_face: '🙃',
  wink: '😉', blush: '😊', innocent: '😇', heart_eyes: '😍', star_struck: '🤩', kissing_heart: '😘',
  yum: '😋', stuck_out_tongue: '😛', stuck_out_tongue_winking_eye: '😜', zany_face: '🤪', hugging_face: '🤗',
  hugs: '🤗', thinking_face: '🤔', thinking: '🤔', shushing_face: '🤫', zipper_mouth_face: '🤐',
  neutral_face: '😐', expressionless: '😑', no_mouth: '😶', smirk: '😏', unamused: '😒', face_with_rolling_eyes: '🙄',
  roll_eyes: '🙄', grimacing: '😬', relieved: '😌', pensive: '😔', sleepy: '😪', sleeping: '😴', mask: '😷',
  face_with_thermometer: '🤒', nauseated_face: '🤢', exploding_head: '🤯', partying_face: '🥳', sunglasses: '😎',
  nerd_face: '🤓', confused: '😕', worried: '😟', slightly_frowning_face: '🙁', open_mouth: '😮', astonished: '😲',
  flushed: '😳', pleading_face: '🥺', fearful: '😨', cold_sweat: '😰', cry: '😢', sob: '😭', scream: '😱',
  confounded: '😖', persevere: '😣', disappointed: '😞', sweat: '😓', weary: '😩', tired_face: '😫', yawning_face: '🥱',
  triumph: '😤', rage: '😡', angry: '😠', skull: '💀', poop: '💩', hankey: '💩', clown_face: '🤡', ghost: '👻',
  alien: '👽', robot_face: '🤖', robot: '🤖', see_no_evil: '🙈', hear_no_evil: '🙉', speak_no_evil: '🙊',
  saluting_face: '🫡', melting_face: '🫠', face_holding_back_tears: '🥹',
  // 손·사람
  wave: '👋', raised_hand: '✋', hand: '✋', raised_hands: '🙌', clap: '👏', pray: '🙏', handshake: '🤝',
  '+1': '👍', thumbsup: '👍', '-1': '👎', thumbsdown: '👎', ok_hand: '👌', v: '✌️', crossed_fingers: '🤞',
  point_up: '☝️', point_down: '👇', point_left: '👈', point_right: '👉', point_up_2: '👆', muscle: '💪',
  fist: '✊', facepunch: '👊', punch: '👊', writing_hand: '✍️', eyes: '👀', eye: '👁️', brain: '🧠',
  raising_hand: '🙋', bow: '🙇', person_bowing: '🙇', facepalm: '🤦', face_palm: '🤦', shrug: '🤷',
  ok_woman: '🙆', no_good: '🙅', information_desk_person: '💁', tipping_hand_person: '💁',
  man_raising_hand: '🙋‍♂️', woman_raising_hand: '🙋‍♀️', man_bowing: '🙇‍♂️', woman_bowing: '🙇‍♀️',
  man_shrugging: '🤷‍♂️', woman_shrugging: '🤷‍♀️', man_facepalming: '🤦‍♂️', woman_facepalming: '🤦‍♀️',
  runner: '🏃', running: '🏃', dancer: '💃', busts_in_silhouette: '👥', bust_in_silhouette: '👤',
  // 하트·기호
  heart: '❤️', orange_heart: '🧡', yellow_heart: '💛', green_heart: '💚', blue_heart: '💙', purple_heart: '💜',
  black_heart: '🖤', white_heart: '🤍', broken_heart: '💔', sparkling_heart: '💖', two_hearts: '💕',
  heartbeat: '💓', fire: '🔥', sparkles: '✨', star: '⭐', star2: '🌟', dizzy: '💫', boom: '💥', collision: '💥',
  zap: '⚡', '100': '💯', white_check_mark: '✅', heavy_check_mark: '✔️', ballot_box_with_check: '☑️',
  x: '❌', negative_squared_cross_mark: '❎', heavy_multiplication_x: '✖️', warning: '⚠️', no_entry: '⛔',
  no_entry_sign: '🚫', exclamation: '❗', heavy_exclamation_mark: '❗', question: '❓', grey_question: '❔',
  grey_exclamation: '❕', bangbang: '‼️', interrobang: '⁉️', heavy_plus_sign: '➕', heavy_minus_sign: '➖',
  arrow_right: '➡️', arrow_left: '⬅️', arrow_up: '⬆️', arrow_down: '⬇️', arrows_counterclockwise: '🔄',
  repeat: '🔁', new: '🆕', ok: '🆗', up: '🆙', cool: '🆒', free: '🆓', sos: '🆘', red_circle: '🔴',
  large_blue_circle: '🔵', blue_circle: '🔵', large_green_circle: '🟢', green_circle: '🟢', yellow_circle: '🟡',
  orange_circle: '🟠', white_circle: '⚪', black_circle: '⚫', pushpin: '📌', round_pushpin: '📍',
  // 사물·일
  tada: '🎉', confetti_ball: '🎊', balloon: '🎈', gift: '🎁', trophy: '🏆', medal: '🏅', first_place_medal: '🥇',
  rocket: '🚀', bulb: '💡', memo: '📝', pencil: '📝', pencil2: '✏️', page_facing_up: '📄', page_with_curl: '📃',
  clipboard: '📋', calendar: '📆', date: '📅', spiral_calendar_pad: '🗓️', file_folder: '📁', open_file_folder: '📂',
  books: '📚', book: '📖', notebook: '📓', bookmark: '🔖', link: '🔗', mag: '🔍', mag_right: '🔎', lock: '🔒',
  unlock: '🔓', key: '🔑', bell: '🔔', loudspeaker: '📢', mega: '📣', speech_balloon: '💬', thought_balloon: '💭',
  email: '📧', envelope: '✉️', inbox_tray: '📥', outbox_tray: '📤', package: '📦', phone: '☎️', iphone: '📱',
  computer: '💻', desktop_computer: '🖥️', keyboard: '⌨️', camera: '📷', movie_camera: '🎥', tv: '📺',
  chart_with_upwards_trend: '📈', chart_with_downwards_trend: '📉', bar_chart: '📊', moneybag: '💰',
  dollar: '💵', hourglass: '⌛', hourglass_flowing_sand: '⏳', alarm_clock: '⏰', stopwatch: '⏱️', watch: '⌚',
  wrench: '🔧', hammer: '🔨', hammer_and_wrench: '🛠️', gear: '⚙️', construction: '🚧', triangular_flag_on_post: '🚩',
  checkered_flag: '🏁', dart: '🎯', game_die: '🎲', video_game: '🎮', art: '🎨', musical_note: '🎵', notes: '🎶',
  microphone: '🎤', headphones: '🎧', coffee: '☕', tea: '🍵', beer: '🍺', beers: '🍻', pizza: '🍕',
  hamburger: '🍔', cake: '🍰', birthday: '🎂', cookie: '🍪', apple: '🍎', rice: '🍚', ramen: '🍜',
  // 자연·날씨
  sunny: '☀️', cloud: '☁️', umbrella: '☔', snowflake: '❄️', rainbow: '🌈', crescent_moon: '🌙', earth_asia: '🌏',
  seedling: '🌱', herb: '🌿', four_leaf_clover: '🍀', tulip: '🌷', rose: '🌹', cherry_blossom: '🌸', sunflower: '🌻',
  dog: '🐶', cat: '🐱', rabbit: '🐰', bear: '🐻', panda_face: '🐼', tiger: '🐯', pig: '🐷', chicken: '🐔',
  penguin: '🐧', turtle: '🐢', snail: '🐌', bee: '🐝', bug: '🐛', unicorn_face: '🦄', unicorn: '🦄',
  // 교통·장소
  car: '🚗', bus: '🚌', train: '🚆', airplane: '✈️', ship: '🚢', house: '🏠', office: '🏢', school: '🏫',
};

// 피부색 수식어(:raising_hand::skin-tone-2:)는 지운다.
const SHORTCODE = /:([a-z0-9_+-]+):(?::skin-tone-\d:)?/g;

export function emojify(text: string): string {
  return text.replace(SHORTCODE, (whole, name: string) => EMOJI[name] ?? whole);
}
