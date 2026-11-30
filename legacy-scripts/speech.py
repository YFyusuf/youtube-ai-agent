import os
import torch
from TTS.api import TTS

device = "cuda" if torch.cuda.is_available() else "cpu"
print(f"Kullanılan cihaz: {device}")
if device == "cuda":
    print(f"GPU: {torch.cuda.get_device_name(0)}")

output_folder = r"C:\Projeler\klasor\youtube\stok\GTA6\ses"
os.makedirs(output_folder, exist_ok=True)

# Her bir parça burada bir liste elemanı. Istersen ekle/çıkar/değiştir.

parts = [
    # PART 1 - THE HOOK
    """Imagine waiting thirteen years for something you have never experienced.

    During those years, you finish school. You find a job. Your friendships change. Entire chapters of your life begin and end.

    And somewhere in the background, millions of people are still waiting for the same video game.

    Grand Theft Auto Six.

    Before its release, fans examined reflections in windows, counted buildings in trailers, and debated details that appeared on screen for less than a second.

    A single announcement could dominate gaming conversations across the internet.

    Then, on November nineteenth, twenty twenty-six, the wait finally ended.

    But the most interesting part of this story isn't what happens inside the game.

    It's what happened outside it.

    How did an unreleased video game become a shared obsession for an entire generation?

    And why can the anticipation of something sometimes become more powerful than the thing itself?

    To understand that, we need to return to a very different world.

    The year was twenty thirteen.""",
    # PART 2 - THE GAME THAT REFUSED TO DISAPPEAR
    """In September twenty thirteen, Grand Theft Auto Five arrived.

    Smartphones were different. Streaming culture was still developing. Many of today's online creators had not even started their channels.

    Yet Los Santos quickly became a place millions of players recognized.

    Some remember their first chaotic police chase. Others remember driving through the city at night while the radio played.

    And then there were the people who simply enjoyed exploring a world that seemed to have something happening around every corner.

    For many players, GTA Five became attached to a particular period of their lives.

    But the story did not end when they finished the campaign.

    GTA Online kept that world alive.

    Friends organized races, built criminal empires, attempted ridiculous stunts, and turned ordinary evenings into stories they would tell for years.

    Later, role-playing communities created another kind of entertainment. Players became police officers, business owners, taxi drivers, or completely invented characters.

    Viewers could follow entire fictional lives through livestreams.

    GTA was becoming more than a product that people purchased once.

    It was a place they returned to.

    Meanwhile, each new year made the next major installment feel more significant.

    Players weren't only expecting a better game.

    They were hoping for the feeling of discovering a world for the first time again.

    And nostalgia has a strange habit of making those feelings seem even more valuable with time.""",
    # PART 3 - THE PSYCHOLOGY OF WAITING
    """There is something fascinating about anticipation.

    Think about planning a vacation.

    Long before you arrive, you imagine the hotel, the streets, the food, and the experiences waiting for you.

    Your mind starts enjoying a future that hasn't happened yet.

    Psychologists have studied this relationship between anticipation, motivation, and reward.

    The brain responds to expectations and uncertainty, although the process is far more complicated than a simple burst of pleasure.

    Sometimes, the possibility of a reward becomes part of the experience itself.

    GTA Six gave people an enormous space to imagine.

    Would the city feel alive? How realistic would the characters be? What unexpected details would Rockstar hide in the world?

    Because so many answers remained unknown, players could build their own versions of the perfect sequel.

    And those imaginary versions had no technical limitations.

    They could contain every feature someone wanted, every improvement they remembered asking for, and every surprise they hoped to discover.

    The passage of time added another emotional layer.

    Someone who played GTA Five as a teenager might now be an adult with a career and responsibilities.

    Waiting for the sequel became connected to remembering who they used to be.

    That's why the excitement could feel surprisingly personal.

    The game represented a future experience, but it also carried memories from the past.

    When nostalgia and anticipation meet, a product can begin to symbolize an entire period of someone's life.""",
    # PART 4 - HOW THE INTERNET BUILT THE HYPE
    """Of course, millions of people imagining the same game would never remain a private experience.

    The internet turned that anticipation into entertainment.

    Every trailer created new material for discussion.

    One creator analyzed the streets of Vice City. Another examined character animations. Someone else tried to identify a building in the background.

    Fans developed theories, compared screenshots, made memes, and argued over details that might never have been important to the developers.

    And every new interpretation gave everyone else another reason to join the conversation.

    This is one of the most interesting features of modern internet culture.

    A major event no longer depends entirely on the official announcements surrounding it.

    Audiences can create their own ongoing story around the event.

    In GTA Six's case, years of speculation became almost a separate form of entertainment.

    Rockstar's announcements supplied important moments, but communities filled the spaces between them.

    Social media made the cycle even stronger.

    When people reacted to a trailer, their reactions became videos. Those videos inspired discussions, and the discussions produced more content.

    Recommendation systems helped popular material reach people who might not have been actively searching for GTA news.

    Even someone who had never played the series could recognize the excitement.

    Eventually, following GTA Six became a way of participating in internet culture.

    You didn't need to own the game to understand the memes.

    You only needed to know that everyone seemed to be waiting.

    And when enough people share an expectation, watching the crowd becomes interesting in its own right.""",
    # PART 5 - WHEN EXPECTATIONS BECOME IMPOSSIBLE
    """But extraordinary anticipation creates a difficult problem.

    How can a real product compete with something millions of people have been imagining for thirteen years?

    Think about the difference between a dream vacation and an actual vacation.

    In your imagination, the weather is perfect. The hotel looks exactly right. Nothing goes wrong.

    Reality is more complicated.

    And video games are built within real limits.

    Developers work with hardware restrictions, production schedules, technical challenges, and thousands of creative decisions.

    Every feature requires time. Every decision means choosing one possibility over another.

    Meanwhile, audiences are free to imagine unlimited possibilities.

    One player wants a deeply realistic police system. Another wants complete freedom. Someone else expects an enormous map filled with activities.

    These wishes do not always fit together.

    Even a remarkable game cannot become every player's personal fantasy.

    This is why hype can be both powerful and dangerous.

    It creates excitement, attracts attention, and brings communities together.

    But it can also make ordinary imperfections feel like major disappointments.

    An important detail gets lost when people discuss expectations only in terms of success or failure.

    Enjoyment depends partly on the experience itself and partly on what we expected before it began.

    After years of speculation, the challenge was no longer simply releasing GTA Six.

    It was allowing a real game to exist alongside the imaginary versions people had carried in their minds.""",
    # PART 6 - BIGGER THAN GAMING
    """By the time GTA Six arrived, the conversation had moved far beyond traditional gaming communities.

    People who rarely played video games still recognized the name.

    News organizations covered the release. Social media filled with discussions. Friends compared plans for their first hours in the game.

    The excitement crossed languages, countries, and generations.

    That tells us something important about modern entertainment.

    Some cultural moments become valuable because they are shared.

    Think about a major sporting final or the last episode of a television series that everyone is discussing.

    Part of the experience comes from knowing that other people are watching too.

    GTA Six became one of those moments.

    Players wanted to explore its world, but many also wanted to participate in the conversation surrounding it.

    Being there when something finally happens can feel special.

    Especially when the waiting has lasted long enough for people to grow up together.

    Yet there is an interesting contrast here.

    Every player experiences a game individually, through their own choices and discoveries.

    The anticipation, however, belonged to a massive community.

    Millions of separate imaginations were focused on the same approaching date.

    Perhaps that is why the release felt bigger than another addition to a popular franchise.

    It marked the end of a cultural countdown that people had been sharing for years.""",
    # PART 7 - THE FINAL MESSAGE
    """And now, after thirteen years, the waiting is over.

    The trailers have become memories. The theories can finally meet reality. People can explore the world they spent so long imagining.

    But there's something worth remembering about this entire story.

    For years, the most powerful part of GTA Six was a promise.

    A promise of discovery. A promise of excitement. A promise that something extraordinary was waiting just beyond the horizon.

    We do this with many things in life.

    We imagine the perfect holiday, the perfect career, the perfect relationship, or the future moment when everything will finally feel complete.

    Anticipation helps us move forward. It gives ordinary days a sense of possibility.

    But there is a danger in spending so much time imagining tomorrow that we forget to experience today.

    A game cannot give us back the years we spent waiting for it.

    What it can give us is something new to discover, enjoy, and share.

    And perhaps that's the most meaningful part of the GTA Six phenomenon.

    Behind the trailers, the technology, and the enormous attention, there were people.

    People remembering their childhood. People connecting with friends. People finding excitement in the possibility of something they had never seen before.

    The world did not wait thirteen years simply because it needed another video game.

    It waited because imagination, memory, and shared excitement can turn entertainment into something personal.

    And now that the future everyone imagined has finally arrived, there is only one thing left to do.

    Stop waiting for the perfect experience.

    Allow yourself to enjoy the one that's actually here.

    Because sometimes, the best part of the future isn't what we imagined.

    It's what we discover when we finally reach it.""",
]


# regenerate = [3]  # eğer seste herhangi kelime aşımı olursa bunu kullanıyoruz

tts = TTS("tts_models/multilingual/multi-dataset/xtts_v2").to(device)

for i, text in enumerate(parts, start=1):
    # if i not in regenerate:
    #  continue
    file_path = os.path.join(output_folder, f"voice_{i}.wav")
    print(f"Üretiliyor: voice_{i}.wav ...")
    tts.tts_to_file(
        text=text, speaker_wav="referans.wav", language="en", file_path=file_path
    )
    print(f"Bitti: {file_path}")

print("Tüm partlar üretildi.")
