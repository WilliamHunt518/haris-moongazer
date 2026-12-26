#include "Jet.h"

#include "Components/StaticMeshComponent.h"
#include "Engine/World.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Place.h"
#include "ProceduralMeshComponent.h"
#include "Vehicle.h"

using namespace Parts;

namespace
{
	const TArray<FRing> Hull = { { 6.4, -0.2, 0.02, 0.02 }, { 6, -0.18, 0.17, 0.16 }, { 5, -0.09, 0.35, 0.36 }, { 3.8, 0.02, 0.46, 0.54 }, { 2.2, 0.08, 0.54, 0.64 }, { 0.5, 0.08, 0.64, 0.64 },
		{ -2, 0.08, 0.62, 0.6 }, { -4, 0.1, 0.5, 0.48 }, { -5.3, 0.12, 0.36, 0.36 } };
	const TArray<FRing> Canopy = { { 4.1, 0.46, 0.04, 0.04 }, { 3.5, 0.62, 0.33, 0.34 }, { 2.6, 0.7, 0.42, 0.62 }, { 1.4, 0.75, 0.42, 0.62 }, { 0.3, 0.66, 0.32, 0.4 }, { -0.7, 0.55, 0.06, 0.12 } };
	const TArray<FRing> Small = { { 4, 0, 0.02, 0.02 }, { 3.5, 0, 0.26, 0.14 }, { 2, 0, 0.48, 0.29 }, { 0, 0.02, 0.52, 0.36 }, { -2.5, 0.02, 0.42, 0.3 }, { -3.7, 0.02, 0.24, 0.2 } };

	const FLinearColor White(0.6f, 0.62f, 0.64f), Red(0.45f, 0.02f, 0.015f), Grey(0.2f, 0.22f, 0.24f), Pale(0.36f, 0.38f, 0.4f), Black(0.012f, 0.013f, 0.015f), Metal(0.12f, 0.11f, 0.1f), Glass(0.02f, 0.03f, 0.045f),
		Orange(0.85f, 0.25f, 0.02f), Lining(0.022f, 0.024f, 0.027f);

	/** The end of the engine: hot metal, and behind it hot air, which only a thermal camera sees. */
	void Pipe(USceneComponent* Under, double Back, double Up, double Wide)
	{
		Rod(Under, APlace::Exhaust, FVector(Back + 0.25, 0, Up), FVector(Back - 0.2, 0, Up), Wide, Metal);
		Glow(Rod(Under, APlace::Exhaust, FVector(Back - 0.19, 0, Up), FVector(Back - 0.215, 0, Up), 0.82 * Wide, Black), TEXT("Lamp"), FLinearColor(0.05f, 0.012f, 0.004f));
		const TArray<FRing> Core = { { 0, 0, 0.42 * Wide, 0.42 * Wide }, { -2.5, 0, 0.3 * Wide, 0.3 * Wide }, { -4, 0, 0.02, 0.02 } };
		const TArray<FRing> Air = { { 0, 0, 0.5 * Wide, 0.5 * Wide }, { -5, 0, 0.75 * Wide, 0.75 * Wide }, { -9, 0, 0.5 * Wide, 0.5 * Wide }, { -12, 0, 0.02, 0.02 } };
		for (UProceduralMeshComponent* One : { Loft(Under, APlace::Exhaust, Core, 0, -4, 0, 360, 0, Black, FVector(-Back + 0.3, 0, -Up)), Loft(Under, APlace::Plume, Air, -2.6, -12, 0, 360, 0, Black, FVector(-Back + 0.3, 0, -Up)) })
		{
			One->SetRenderInMainPass(false);
			One->SetCastShadow(false);
		}
	}

	void Tips(USceneComponent* Under, const FVector& Tip, const FVector& Tail, TArray<TObjectPtr<USceneComponent>>& Lights)
	{
		for (const double Side : { -1.0, 1.0 })
		{
			UStaticMeshComponent* Lamp = Add(Under, APlace::Vehicle, Ball, Tip * FVector(1, Side, 1), FVector(0.14, 0.08, 0.08), FLinearColor::White);
			Glow(Lamp, TEXT("Lamp"), (Side < 0 ? FLinearColor(1, 0.02f, 0.01f) : FLinearColor(0.02f, 1, 0.15f)) * 90);
			Lights.Add(Lamp);
		}
		UStaticMeshComponent* Behind = Add(Under, APlace::Vehicle, Ball, Tail, FVector(0.1), FLinearColor::White);
		Glow(Behind, TEXT("Lamp"), FLinearColor(60, 60, 60));
		Lights.Add(Behind);
	}
}

void Jet::Outside(USceneComponent* Under, TArray<TObjectPtr<USceneComponent>>& Lights)
{
	const int32 Cool = APlace::Skin;
	Loft(Under, Cool, Hull, 6.4, -4, 0, 360, 0, White);
	Loft(Under, APlace::Vehicle, Hull, -4, -5.3, 0, 360, 0, White); // round the hot end of the engine
	Loft(Under, Cool, Hull, 5.6, 3.95, -50, 50, 0.006, Black);      // so that the sun on the nose doesn't blind the pilot
	Loft(Under, Cool, Hull, 5.4, -5.2, 84, 98, 0.008, Red);         // a stripe along each side
	Loft(Under, Cool, Hull, 5.4, -5.2, 262, 276, 0.008, Red);
	Loft(Under, Cool, Canopy, 4.1, -0.7, 0, 360, 0, Glass);
	for (const double X : { 3.03, 1.75, 0.25 })
	{
		Loft(Under, Cool, Canopy, X + 0.06, X - 0.06, -110, 110, 0.012, White); // its bows
	}
	for (const double Side : { -1.0, 1.0 })
	{
		Prism(Under, Cool, { { 1.9, 0.38 }, { 1.65, -0.3 }, { -1.8, -0.24 }, { -1.8, 0.3 } }, 0.2, 0.2, White, FVector(0, -Side * 0.68, 0)); // the intakes
		Prism(Under, Cool, { { 1.92, 0.33 }, { 1.7, -0.25 }, { 1.6, -0.25 }, { 1.6, 0.33 } }, 0.16, 0.16, Black, FVector(0, -Side * 0.68, 0));
		Fin(Under, Cool, FVector(1.1, Side * 0.5, -0.22), 2.9, FVector(-0.75, Side * 4.75, -0.02), 1.05, 0.1, White);
		Fin(Under, Cool, FVector(-0.52, Side * 4.1, -0.044), 1.27, FVector(-0.76, Side * 4.78, -0.018), 1.04, 0.108, Red); // the ends of the wings
		Fin(Under, Cool, FVector(-3.6, Side * 0.35, 0.16), 1.35, FVector(-4.7, Side * 2.15, 0), 0.75, 0.08, White);
	}
	Fin(Under, Cool, FVector(-2.2, 0, 0.55), 2.6, FVector(-4.5, 0, 2.7), 1, 0.08, Red);
	Rod(Under, Cool, FVector(6.35, 0, -0.2), FVector(7.1, 0, -0.2), 0.035, Metal);
	Pipe(Under, -5.3, 0.12, 0.66);
	Tips(Under, FVector(-1.1, 4.8, -0.02), FVector(-5.55, 0, 2.65), Lights);
}

void Jet::Uncrewed(USceneComponent* Under, TArray<TObjectPtr<USceneComponent>>& Lights)
{
	const int32 Cool = APlace::Skin;
	Loft(Under, Cool, Small, 4, -2.6, 0, 360, 0, Pale);
	Loft(Under, APlace::Vehicle, Small, -2.6, -3.7, 0, 360, 0, Pale);
	Prism(Under, Cool, { { 0.9, 0.3 }, { 0.6, 0.62 }, { -0.6, 0.58 }, { -2.2, 0.28 } }, 0.32, 0.22, Pale); // the intake, on its back
	Prism(Under, Cool, { { 0.93, 0.32 }, { 0.64, 0.58 }, { 0.5, 0.58 }, { 0.5, 0.32 } }, 0.27, 0.19, Black);
	Loft(Under, Cool, Small, 2.7, 2.45, 0, 360, 0.006, Orange);
	Add(Under, Cool, Ball, FVector(3.4, 0, -0.16), FVector(0.26, 0.2, 0.2), Black); // its camera
	for (const double Side : { -1.0, 1.0 })
	{
		Fin(Under, Cool, FVector(1, Side * 0.4, 0), 2.1, FVector(-1.1, Side * 3.7, 0.08), 0.8, 0.1, Pale);
		Fin(Under, Cool, FVector(-0.85, Side * 3.3, 0.07), 0.98, FVector(-1.11, Side * 3.72, 0.08), 0.79, 0.108, Orange);
		Fin(Under, Cool, FVector(-2.1, Side * 0.25, 0.18), 1.25, FVector(-3.4, Side * 1.25, 1.15), 0.6, 0.08, Pale);
	}
	Pipe(Under, -3.7, 0.02, 0.42);
	Tips(Under, FVector(-1.4, 3.73, 0.08), FVector(-3.95, 0, 0.3), Lights);
}

void Jet::Inside(USceneComponent* Under)
{
	const int32 Warm = APlace::Wall;
	const auto Bow = [&](double X, double Thick) // across, over the head
	{
		for (int32 I = 0; I < 16; ++I)
		{
			const auto At = [&](int32 K) { return Skin(Canopy, X, -112 + 224.0 * K / 16, -0.02) - Eye; };
			Rod(Under, Warm, At(I), At(I + 1), Thick, Lining);
			Add(Under, Warm, Ball, At(I + 1), FVector(Thick), Lining);
		}
	};
	Bow(3.03, 0.045);
	Bow(1.75, 0.07);
	for (const double Side : { -1.0, 1.0 })
	{
		for (int32 I = 0; I < 12; ++I) // the lower edge of the canopy
		{
			const auto At = [&](int32 K) { return Skin(Canopy, 3.95 - 3.2 * K / 12, Side * 108, -0.01) - Eye; };
			Rod(Under, Warm, At(I), At(I + 1), 0.06, Lining);
		}
		Prism(Under, Warm, { { 3.2, 0.1 }, { 3.2, 0.58 }, { 1.2, 0.58 }, { 1.2, 0.1 } }, 0.07, 0.07, Lining, Eye - FVector(0, Side * 0.43, 0)); // the sides
		Add(Under, Warm, Cube, FVector(2.55, Side * 0.32, 0.34) - Eye, FVector(1.1, 0.16, 0.05), FLinearColor(0.035f, 0.037f, 0.04f));
	}
	Rod(Under, Warm, FVector(2.8, -0.32, 0.36) - Eye, FVector(2.84, -0.32, 0.5) - Eye, 0.045, Black);    // the throttle, on the left
	Rod(Under, Warm, FVector(2.95, 0, 0.05) - Eye, FVector(2.9, 0, 0.36) - Eye, 0.045, Black);           // and the stick
	Prism(Under, Warm, { { 3.34, 0.8 }, { 3.98, 0.6 }, { 3.98, 0.5 }, { 3.34, 0.74 } }, 0.4, 0.4, Black, Eye); // above the panel
	Prism(Under, Warm, { { 3.42, 0.72 }, { 3.7, 0.65 }, { 3.7, 0 }, { 3.42, 0 } }, 0.36, 0.36, Lining, Eye);
	Add(Under, Warm, Cube, FVector(1.62, 0, 0.6) - Eye, FVector(0.1, 0.7, 1.1), Lining);                 // the back of the seat
	Loft(Under, Warm, Hull, 6.4, 3.75, -100, 100, 0, White, Eye);                                         // the nose, as it is from outside
	Loft(Under, Warm, Hull, 5.6, 3.8, -50, 50, 0.006, Black, Eye);
	Rod(Under, Warm, FVector(6.35, 0, -0.2) - Eye, FVector(7.1, 0, -0.2) - Eye, 0.035, Metal);
	// Nothing here casts a shadow, so only what is outside gets the sun
	TArray<USceneComponent*> All;
	Under->GetChildrenComponents(true, All);
	for (USceneComponent* One : All)
	{
		if (UPrimitiveComponent* Part = Cast<UPrimitiveComponent>(One))
		{
			Part->SetLightingChannels(false, false, true);
		}
	}
	for (const double Side : { -1.0, 1.0 }) // the wings are far back, but there when one looks round
	{
		Fin(Under, Warm, FVector(1.1, Side * 0.5, -0.22) - Eye, 2.9, FVector(-0.75, Side * 4.75, -0.02) - Eye, 1.05, 0.1, White);
		Fin(Under, Warm, FVector(-0.52, Side * 4.1, -0.044) - Eye, 1.27, FVector(-0.76, Side * 4.78, -0.018) - Eye, 1.04, 0.108, Red);
	}
}

// ----- The glass -----

namespace
{
	constexpr double Far = 0.72, Half = 0.088; // metres from the eye, and from the middle of the glass to what is still shown on it
}

void Jet::FHeadUp::Build(USceneComponent* Under)
{
	UMaterialInterface* Lamp = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Look/Lamp.Lamp"), nullptr, LOAD_NoWarn);
	if (!Lamp)
	{
		return;
	}
	Green = UMaterialInstanceDynamic::Create(Lamp, Under->GetOwner());
	const auto Plane = [](USceneComponent* On, const FVector& At, const FRotator& Turn)
	{
		USceneComponent* New = NewObject<USceneComponent>(On->GetOwner());
		New->SetupAttachment(On);
		New->SetRelativeLocationAndRotation(At * 100, Turn);
		New->RegisterComponent();
		return New;
	};
	// X up, Y to the right, Z towards the eye
	Glass = Plane(Under, FVector(Far, 0, 0), FRotationMatrix::MakeFromZY(FVector::BackwardVector, FVector::RightVector).Rotator());
	const FLinearColor Frame(0.02f, 0.021f, 0.023f);
	for (const double Side : { -1.0, 1.0 })
	{
		Rod(Glass, APlace::Wall, FVector(-0.3, Side * 0.15, 0), FVector(-0.13, Side * 0.155, 0), 0.008, Frame);
	}
	Ladder = Plane(Glass, FVector::ZeroVector, FRotator::ZeroRotator);
	for (int32 Angle = -85; Angle <= 85; Angle += 5)
	{
		FRung& Rung = Rungs.AddDefaulted_GetRef();
		Rung.Angle = Angle;
		const double Long = Angle == 0 ? 0.075 : Angle % 10 == 0 ? 0.036 : 0.022, From = 0.022;
		for (const double Side : { -1.0, 1.0 })
		{
			for (int32 I = 0; I < (Angle < 0 ? 3 : 1); ++I) // broken below the horizon
			{
				const double Piece = Angle < 0 ? Long / 4 : Long;
				Rung.Bars.Add(Mark(Ladder, Cube, FVector(0, Side * (From + Piece / 2 + I * 1.5 * Piece), 0), FVector(0.0024, Piece, 0.0005), Green));
			}
		}
		if (Angle != 0 && Angle % 10 == 0)
		{
			Rung.Number.Build(Ladder, FVector(0, From + Long + 0.013, 0), 0.0095, 2, Green, 0.002);
		}
	}
	// Where the nose points, and a small ring of four where it goes
	Mark(Glass, Cube, FVector(0, -0.013, 0), FVector(0.0024, 0.012, 0.0005), Green);
	Mark(Glass, Cube, FVector(0, 0.013, 0), FVector(0.0024, 0.012, 0.0005), Green);
	for (int32 I = 0; I < 4; ++I)
	{
		Going.Add(Mark(Glass, Cube, FVector::ZeroVector, FVector(0.0024, 0.0075, 0.0005), Green, FRotator(0, 45 + 90 * I, 0)));
	}
	Speed.Build(Glass, FVector(0, -0.118, 0), 0.019, 3, Green, 0.0028);
	Height.Build(Glass, FVector(0, 0.115, 0), 0.019, 4, Green, 0.0028);
	Heading.Build(Glass, FVector(0.112, 0, 0), 0.017, 3, Green, 0.0028);
}

void Jet::FHeadUp::Show(const AVehicle& Own, const APlace& Place, const AActor& Cockpit, double Dark)
{
	if (!Glass)
	{
		return;
	}
	Green->SetVectorParameterValue(TEXT("Color"), FLinearColor(0.1f, 2.6f, 0.4f) * static_cast<float>(FMath::Lerp(1.0, 0.1, Dark)));
	const FQuat Way = Cockpit.GetActorQuat();
	const FVector Up = Way.UnrotateVector(FVector::UpVector);
	const double Pitch = FMath::RadiansToDegrees(FMath::Asin(FMath::Clamp(Up.X, -1.0, 1.0)));
	const double Turn = FMath::RadiansToDegrees(FMath::Atan2(Up.Y, Up.Z));
	Ladder->SetRelativeRotation(FRotator(0, Turn, 0));
	for (FRung& Rung : Rungs)
	{
		const double Off = Rung.Angle - Pitch, At = Far * FMath::Tan(FMath::DegreesToRadians(FMath::Clamp(Off, -45.0, 45.0)));
		const bool bIn = FMath::Abs(At) < Half;
		for (UStaticMeshComponent* Bar : Rung.Bars)
		{
			Bar->SetVisibility(bIn);
			Bar->SetRelativeLocation(FVector(At * 100, Bar->GetRelativeLocation().Y, 0));
		}
		if (!Rung.Number.Bars.IsEmpty())
		{
			Rung.Number.Write(FMath::RoundToInt32(FMath::Abs(Rung.Angle)), bIn);
			Rung.Number.MoveTo(At);
		}
	}
	const FVector To = Way.UnrotateVector(Own.Going());
	const bool bGoes = To.X > 1500;
	for (int32 I = 0; I < Going.Num(); ++I)
	{
		const FVector2D On = bGoes ? FVector2D(Far * To.Z / To.X, Far * To.Y / To.X).ClampAxes(-0.1, 0.1) : FVector2D::ZeroVector;
		Going[I]->SetVisibility(bGoes);
		Going[I]->SetRelativeLocation((FVector(On, 0) + FRotator(0, 45 + 90 * I, 0).RotateVector(FVector(0.0055, 0, 0))) * 100);
	}
	double Lat, Lng, High;
	Place.Whereabouts(Own.GetActorLocation(), Lat, Lng, High);
	Fast = FMath::Lerp(Fast, Own.Fast(), 1 - FMath::Exp(-Own.GetWorld()->GetDeltaSeconds() / 0.3));
	Speed.Write(FMath::RoundToInt32(Fast));
	Height.Write(FMath::RoundToInt32(High));
	Heading.Write(FMath::RoundToInt32(FRotator::ClampAxis(Own.GetActorRotation().Yaw + 90)) % 360, true, true);
}
