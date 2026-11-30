import os
import time
import requests
from dotenv import load_dotenv

# .env dosyasını yükle
load_dotenv()

FAL_KEY = os.getenv("FAL_KEY")
if not FAL_KEY:
    raise ValueError("FAL_KEY bulunamadı! .env dosyasını kontrol et.")

output_dir = r"C:\Projeler\klasor\youtube\stok\GTA6\gorseller"
os.makedirs(output_dir, exist_ok=True)

STYLE_SUFFIX = (
    ", cinematic YouTube documentary still frame, "
    "premium photorealistic editorial photography, "
    "gaming culture, modern technology and human psychology, "
    "compelling visual storytelling with authentic emotions, "
    "cinematic composition, realistic people and environments, "
    "dramatic but believable lighting, atmospheric depth, "
    "subtle neon pink, purple and cyan highlights where appropriate, "
    "natural skin tones, balanced cinematic contrast, "
    "35mm film photography, fine film grain, "
    "realistic textures, professional color grading, "
    "highly detailed environmental storytelling, "
    "visually engaging without excessive artificial effects, "
    "16:9 horizontal widescreen composition, "
    "clear subject and strong focal point, "
    "no text, no subtitles, no typography, no logos, "
    "no watermarks, no readable interface text, "
    "no fake game screenshots, no distorted faces, "
    "no extra fingers, no deformed hands, no duplicated people"
)


def generate_image(prompt, filename):
    url = "https://fal.run/fal-ai/flux/schnell"

    headers = {"Authorization": f"Key {FAL_KEY}", "Content-Type": "application/json"}

    payload = {
        "prompt": prompt + STYLE_SUFFIX,
        "image_size": "landscape_16_9",
        "num_inference_steps": 4,
        "num_images": 1,
    }

    response = requests.post(url, headers=headers, json=payload)
    response.raise_for_status()

    data = response.json()
    image_url = data["images"][0]["url"]

    img_data = requests.get(image_url).content
    filepath = os.path.join(output_dir, filename)

    with open(filepath, "wb") as f:
        f.write(img_data)

    print("Kaydedildi:", filepath)


prompts = {
    # PART 1 - THE HOOK: THIRTEEN YEARS OF WAITING
    "01_thirteen_year_wait.png": (
        "Cinematic wide shot of a young adult gamer sitting alone "
        "in a dark modern apartment, staring at a large television "
        "displaying the atmospheric silhouette of a fictional "
        "tropical open-world city, colorful neon lights outside "
        "the window, powerful mood of anticipation, "
        "the feeling of waiting years for a major video game release"
    ),
    "02_gaming_generations.png": (
        "Thoughtful cinematic split-era composition showing "
        "a teenager playing a video game in a modest bedroom "
        "in 2013 on the left and the same person as an adult "
        "playing in a modern gaming room in 2026 on the right, "
        "realistic evolution of gaming technology and personal life, "
        "strong emotional connection between past and present"
    ),
    "03_global_gaming_event.png": (
        "Wide cinematic documentary shot of a diverse group "
        "of excited gamers gathered around a large television "
        "inside a modern gaming lounge, reacting to the reveal "
        "of a spectacular fictional neon coastal city, "
        "expressions of excitement and disbelief, "
        "authentic gaming culture and shared anticipation"
    ),
    # PART 2 - THE GAME THAT REFUSED TO DISAPPEAR
    "04_gaming_in_2013.png": (
        "Nostalgic documentary photograph of a teenage gamer "
        "playing an open-world video game on a television "
        "in a realistic 2013 bedroom, older console on the shelf, "
        "posters without readable text, simple gaming setup, "
        "warm evening lighting, authentic early 2010s atmosphere"
    ),
    "05_open_world_freedom.png": (
        "Beautiful cinematic visualization of an expansive "
        "fictional modern American city inspired by Southern "
        "California, winding highways, distant mountains, "
        "dense skyscrapers and cars moving through the streets, "
        "golden sunset reflecting on buildings, "
        "sense of discovery and freedom in open-world gaming, "
        "realistic editorial architectural visualization"
    ),
    "06_friends_gaming_online.png": (
        "Documentary style image of three close friends "
        "playing multiplayer video games together "
        "in a comfortable apartment at night, "
        "gaming controllers in their hands, "
        "laughing naturally at a shared unexpected moment, "
        "large television showing an abstract fictional city scene, "
        "warm lighting and genuine friendship"
    ),
    # PART 3 - THE PSYCHOLOGY OF ANTICIPATION
    "07_imagining_the_future.png": (
        "Intimate cinematic photograph of a young adult "
        "sitting at a desk at night watching a gaming trailer "
        "on a large monitor, soft reflections of a tropical "
        "neon city on their face, thoughtful excited expression, "
        "visual metaphor for imagination and anticipation, "
        "realistic surroundings and natural lighting"
    ),
    "08_the_perfect_imaginary_game.png": (
        "Conceptual cinematic visualization of a gamer "
        "standing before a huge panoramic window overlooking "
        "a breathtaking fictional coastal city filled with "
        "skyscrapers, beaches, highways and glowing nightlife, "
        "dreamlike yet photorealistic atmosphere, "
        "the city representing an imagined perfect video game, "
        "dramatic sunset and a powerful sense of possibility"
    ),
    "09_nostalgia_and_memory.png": (
        "Emotional documentary scene of an adult gamer "
        "holding an old video game controller while sitting "
        "in a modern bedroom, an older gaming console "
        "resting on a nearby shelf, soft afternoon sunlight, "
        "thoughtful expression remembering teenage years, "
        "subtle feeling of nostalgia and the passage of time"
    ),
    # PART 4 - HOW THE INTERNET BUILT THE HYPE
    "10_trailer_analysis.png": (
        "Modern gaming content creator sitting at a desk "
        "with two large monitors analyzing a fictional "
        "open-world video game trailer frame by frame, "
        "one monitor showing a detailed tropical city street "
        "and the other displaying an enlarged architectural detail, "
        "microphone and camera equipment, serious concentration, "
        "no readable screen text"
    ),
    "11_internet_hype.png": (
        "Cinematic documentary scene of multiple young adults "
        "watching gaming news and reaction videos "
        "on phones and laptops in different parts of a lively cafe, "
        "excited expressions and animated conversations, "
        "abstract colorful video thumbnails on screens, "
        "realistic depiction of viral internet culture, "
        "no readable words or platform logos"
    ),
    "12_global_online_community.png": (
        "Wide cinematic editorial photograph of a large "
        "international gaming convention audience "
        "watching a major video game announcement "
        "on an enormous stage screen, colorful neon lighting, "
        "many spectators raising their phones, "
        "electric atmosphere of collective excitement, "
        "fictional game imagery without logos or readable text"
    ),
    # PART 5 - WHEN EXPECTATIONS BECOME IMPOSSIBLE
    "13_expectation_vs_reality.png": (
        "Symbolic cinematic composition of a gamer sitting "
        "before a large screen showing an impossibly beautiful "
        "fictional virtual city, while a smaller realistic "
        "game environment appears reflected in a nearby monitor, "
        "subtle contrast between imagination and reality, "
        "thoughtful mood, natural human anatomy and realistic lighting"
    ),
    "14_game_development_pressure.png": (
        "Realistic documentary photograph of a professional "
        "video game development studio late in the evening, "
        "several developers working at computers displaying "
        "abstract 3D environments, animation tools and game assets, "
        "complex production environment, serious focused expressions, "
        "cinematic office lighting, no readable text or logos, "
        "not depicting a specific real studio"
    ),
    "15_impossible_expectations.png": (
        "Intimate cinematic portrait of a young gamer "
        "sitting thoughtfully in front of a television "
        "after playing a highly anticipated fictional video game, "
        "controller resting loosely in their hands, "
        "soft colorful screen light across their face, "
        "ambiguous mixture of wonder and reflection, "
        "natural emotionally nuanced documentary style"
    ),
    # PART 6 - BIGGER THAN GAMING
    "16_worldwide_gaming_culture.png": (
        "Cinematic wide shot of a diverse international group "
        "of gamers gathered in a lively gaming lounge, "
        "large screens displaying a fictional tropical "
        "open-world city, people discussing and smiling, "
        "authentic shared excitement across different backgrounds, "
        "warm human atmosphere mixed with colorful screen light"
    ),
    "17_shared_cultural_moment.png": (
        "Wide cinematic scene of an enormous gaming event "
        "with a crowd celebrating the release of a long-awaited "
        "video game, colorful stage illumination, "
        "large fictional city imagery on background screens, "
        "genuine excitement and a sense of collective history, "
        "documentary realism, no visible brand logos"
    ),
    "18_different_generations.png": (
        "Warm documentary photograph of two generations "
        "of video game enthusiasts, a young adult and "
        "an older sibling, sitting together in a living room "
        "sharing gaming memories, classic and modern controllers "
        "on a wooden table, both laughing naturally, "
        "evening light creating a nostalgic atmosphere"
    ),
    # PART 7 - THE FINAL MESSAGE
    "19_the_wait_is_over.png": (
        "Cinematic photograph of an adult gamer sitting "
        "quietly in front of a large television displaying "
        "the beautiful sunrise over a fictional tropical "
        "open-world city, controller in hand, "
        "calm expression of anticipation finally becoming reality, "
        "subtle emotional atmosphere, natural cinematic lighting"
    ),
    "20_enjoying_the_present.png": (
        "Two close friends relaxing together on a sofa "
        "after an evening of playing video games, "
        "controllers resting on a nearby coffee table, "
        "sharing a meaningful conversation and smiling, "
        "warm comfortable apartment lighting, "
        "authentic human connection and enjoyment of the moment"
    ),
    "21_the_future_we_imagined.png": (
        "Powerful final cinematic wide shot of a single "
        "person standing on a rooftop at sunset looking "
        "toward a sprawling modern coastal city, "
        "warm orange sky blending with distant purple "
        "and pink neon lights, vast horizon suggesting "
        "possibility, discovery and the future, "
        "hopeful emotional atmosphere, "
        "photorealistic documentary cinematography"
    ),
}


for filename, prompt in prompts.items():
    try:
        generate_image(prompt, filename)
        time.sleep(1)
    except Exception as e:
        print(f"Hata oluştu ({filename}): {e}")
