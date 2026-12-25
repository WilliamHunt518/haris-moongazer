#include "Driven.h"

#include "Components/SpotLightComponent.h"
#include "Components/StaticMeshComponent.h"
#include "Parts.h"
#include "Place.h"
#include "ProceduralMeshComponent.h"

using namespace Parts;

namespace
{
	const int32 Skin = APlace::Skin, Hot = APlace::Vehicle, Cool = APlace::Wall; // for the thermal camera
	const FLinearColor White(0.42f, 0.43f, 0.44f), Red(0.5f, 0.03f, 0.02f), Orange(0.85f, 0.2f, 0.02f), Black(0.018f, 0.019f, 0.021f), Grey(0.16f, 0.17f, 0.18f), Glass(0.02f, 0.035f, 0.05f), Metal(0.35f, 0.36f, 0.37f);
	// How deep the boat sits: its tubes just touch the water
	constexpr double Deep = 0.24;
	const FVector BoatEye(-0.55, 0, 1.72), TruckEye(0.02, 0.38, 1.5);

	/** From one point to the next, with a ball at each bend. */
	void Pipe(USceneComponent* Under, int32 Kind, const TArray<FVector>& Points, double Thick, const FLinearColor& Colour, const FVector& Middle)
	{
		for (int32 I = 0; I < Points.Num(); ++I)
		{
			Add(Under, Kind, Ball, Points[I] - Middle, FVector(Thick), Colour);
			if (I > 0)
			{
				Rod(Under, Kind, Points[I - 1] - Middle, Points[I] - Middle, Thick, Colour);
			}
		}
	}

	/** What is seen of the boat from outside and from the console alike. */
	void Hull(USceneComponent* Under, const FVector& Middle)
	{
		Prism(Under, Skin, { { -3.2, -0.35 }, { 2, -0.35 }, { 3.15, 0.45 }, { -3.2, 0.45 } }, 0.35, 1, Grey, Middle);
		Add(Under, Skin, Cube, FVector(-0.6, 0, 0.45) - Middle, FVector(5.1, 1.8, 0.04), FLinearColor(0.09f, 0.095f, 0.1f)); // the deck
		for (const double Side : { -1.0, 1.0 })
		{
			TArray<FVector> Tube = { FVector(-3.45, Side * 1.02, 0.52), FVector(-3.2, Side * 1.02, 0.52), FVector(1.2, Side * 1.02, 0.55) };
			for (int32 I = 1; I <= 8; ++I) // the bow
			{
				const double Turn = UE_HALF_PI * I / 8;
				Tube.Add(FVector(1.2 + 2.2 * FMath::Sin(Turn), Side * 1.02 * FMath::Cos(Turn), 0.55 + 0.32 * FMath::Square(FMath::Sin(Turn))));
			}
			Pipe(Under, Skin, Tube, 0.46, Orange, Middle);
			Rod(Under, Skin, FVector(-3.2, Side * 1.24, 0.52) - Middle, FVector(1.2, Side * 1.24, 0.55) - Middle, 0.06, Black); // the rubbing strake
			Rod(Under, Skin, FVector(-2.4, Side * 0.95, 0.765) - Middle, FVector(1, Side * 0.95, 0.79) - Middle, 0.035, Black);   // the grab line
		}
		Prism(Under, Skin, { { 1.35, 0.47 }, { 2.7, 0.62 }, { 2.7, 0.78 }, { 1.35, 0.78 } }, 0.65, 0.5, White, Middle); // the bow locker
		Rod(Under, Skin, FVector(2.85, 0, 0.75) - Middle, FVector(2.85, 0, 1.05) - Middle, 0.07, Metal);
	}

	void Console(USceneComponent* Under, const FVector& Middle)
	{
		Prism(Under, Skin, { { -0.05, 0.47 }, { 0.85, 0.47 }, { 0.62, 1.3 }, { 0.12, 1.3 } }, 0.52, 0.46, White, Middle);
		// The frame of the windscreen
		for (const double Side : { -1.0, 1.0 })
		{
			Pipe(Under, Cool, { FVector(0.1, Side * 0.5, 1.28), FVector(0.64, Side * 0.47, 1.3), FVector(0.4, Side * 0.43, 1.98) }, 0.032, Black, Middle);
			Rod(Under, Cool, FVector(0.1, Side * 0.5, 1.28) - Middle, FVector(0.4, Side * 0.43, 1.98) - Middle, 0.024, Black);
		}
		Rod(Under, Cool, FVector(0.64, -0.47, 1.3) - Middle, FVector(0.64, 0.47, 1.3) - Middle, 0.032, Black);
		Rod(Under, Cool, FVector(0.4, -0.43, 1.98) - Middle, FVector(0.4, 0.43, 1.98) - Middle, 0.032, Black);
	}

	/** Behind the driver: the seats, the arch with the mast, and the motors. */
	void Stern(USceneComponent* Under, const FVector& Middle)
	{
		for (const double X : { -0.75, -1.65 })
		{
			Prism(Under, Skin, { { X - 0.4, 0.47 }, { X + 0.3, 0.47 }, { X + 0.25, 1 }, { X - 0.4, 1 } }, 0.2, 0.24, Black, Middle);
			Add(Under, Skin, Cube, FVector(X - 0.36, 0, 1.18) - Middle, FVector(0.09, 0.44, 0.4), Black);
		}
		for (const double Side : { -1.0, 1.0 })
		{
			Pipe(Under, Cool, { FVector(-2.55, Side * 0.9, 0.6), FVector(-2.75, Side * 0.8, 2.05), FVector(-2.75, 0, 2.2) }, 0.07, Metal, Middle);
			// Two outboards
			Prism(Under, Hot, { { -3.85, 0.7 }, { -3.3, 0.7 }, { -3.32, 1.2 }, { -3.5, 1.32 }, { -3.8, 1.22 } }, 0.17, 0.14, Black, Middle);
			UStaticMeshComponent* Leg = Add(Under, Hot, Cube, FVector(-3.55, 0, 0.2) - Middle, FVector(0.22, 0.12, 1), Black);
			Leg->AddLocalOffset(FVector(0, Side * 42, 0));
			TArray<USceneComponent*> All;
			Under->GetChildrenComponents(false, All);
			All.Last(1)->AddLocalOffset(FVector(0, Side * 42, 0));
		}
		Rod(Under, Cool, FVector(-2.75, 0, 2.2) - Middle, FVector(-2.75, 0, 2.85) - Middle, 0.05, Metal);
		Add(Under, Cool, Drum, FVector(-2.75, 0, 2.38) - Middle, FVector(0.5, 0.5, 0.16), White); // the radar
	}

	/** The bonnet and wings: the engine is under it. */
	void Bonnet(USceneComponent* Under, const FVector& Middle)
	{
		Prism(Under, Hot, { { 1, 0.55 }, { 2.4, 0.55 }, { 2.45, 0.88 }, { 2.32, 1.04 }, { 1, 1.13 } }, 0.92, 0.84, White, Middle);
	}

	void Mirrors(USceneComponent* Under, const FVector& Middle)
	{
		for (const double Side : { -1.0, 1.0 })
		{
			Rod(Under, Cool, FVector(0.78, Side * 0.86, 1.17) - Middle, FVector(0.8, Side * 1.04, 1.2) - Middle, 0.025, Black);
			Add(Under, Cool, Cube, FVector(0.82, Side * 1.1, 1.24) - Middle, FVector(0.06, 0.17, 0.13), Black);
		}
	}

	USpotLightComponent* Beam(USceneComponent* Under, const FVector& At)
	{
		USpotLightComponent* Light = NewObject<USpotLightComponent>(Under->GetOwner());
		Light->SetupAttachment(Under);
		Light->SetRelativeLocationAndRotation(At * 100, FRotator(-4, 0, 0));
		Light->SetIntensityUnits(ELightUnits::Candelas);
		Light->SetIntensity(500);
		Light->SetAttenuationRadius(6000);
		Light->SetInnerConeAngle(12);
		Light->SetOuterConeAngle(32);
		Light->SetLightColor(FLinearColor(1, 0.94f, 0.82f));
		Light->RegisterComponent();
		return Light;
	}

	UStaticMeshComponent* Bulb(USceneComponent* Under, const FVector& At, double Wide, const FLinearColor& Colour)
	{
		UStaticMeshComponent* New = Add(Under, Hot, Ball, At, FVector(Wide), FLinearColor::White);
		Glow(New, TEXT("Lamp"), Colour);
		return New;
	}

	void Boat(USceneComponent* Under, TArray<TObjectPtr<USceneComponent>>& Lights)
	{
		const FVector Here = FVector::ZeroVector;
		Hull(Under, Here);
		Console(Under, Here);
		Prism(Under, Cool, { { 0.645, 1.31 }, { 0.41, 1.97 }, { 0.42, 1.98 }, { 0.655, 1.32 } }, 0.45, 0.42, Glass, Here);
		Stern(Under, Here);
		Lights.Add(Bulb(Under, FVector(-2.75, 0, 2.9), 0.11, FLinearColor(40, 40, 40)));
		Lights.Add(Bulb(Under, FVector(2.85, -0.05, 1.08), 0.09, FLinearColor(60, 1, 0.5f)));
		Lights.Add(Bulb(Under, FVector(2.85, 0.05, 1.08), 0.09, FLinearColor(1, 60, 9)));
	}

	void Truck(USceneComponent* Under, TArray<TObjectPtr<USceneComponent>>& Lights)
	{
		const FVector Here = FVector::ZeroVector;
		Bonnet(Under, Here);
		Prism(Under, Skin, { { -0.72, 0.5 }, { 1, 0.5 }, { 1, 1.13 }, { -0.72, 1.13 } }, 0.92, 0.88, White, Here);
		Prism(Under, Skin, { { -0.72, 1.12 }, { 1, 1.12 }, { 0.32, 1.78 }, { -0.55, 1.8 } }, 0.87, 0.68, White, Here);
		// Glass: a pane before, one behind, and two on each side in one
		Prism(Under, Cool, { { 0.95, 1.18 }, { 0.36, 1.755 }, { 0.375, 1.77 }, { 0.965, 1.195 } }, 0.79, 0.66, Glass, Here);
		Prism(Under, Cool, { { -0.72, 1.2 }, { -0.58, 1.73 }, { -0.565, 1.73 }, { -0.7, 1.2 } }, 0.75, 0.62, Glass, Here);
		Prism(Under, Cool, { { -0.6, 1.19 }, { 0.8, 1.19 }, { 0.28, 1.71 }, { -0.5, 1.72 } }, 0.86, 0.708, Glass, Here);
		// The bed behind, open above
		Add(Under, Skin, Cube, FVector(-1.56, 0, 0.68), FVector(1.7, 1.8, 0.28), Black);
		Add(Under, Skin, Cube, FVector(-2.4, 0, 0.86), FVector(0.06, 1.78, 0.54), White);
		Add(Under, Cool, Cube, FVector(-2.47, 0, 0.56), FVector(0.12, 1.75, 0.16), Black);
		Add(Under, Cool, Cube, FVector(2.46, 0, 0.62), FVector(0.14, 1.8, 0.2), Black);
		Add(Under, Hot, Cube, FVector(2.43, 0, 0.84), FVector(0.05, 1.05, 0.17), Black); // the grille
		Mirrors(Under, Here);
		for (const double Side : { -1.0, 1.0 })
		{
			Add(Under, Skin, Cube, FVector(-1.56, Side * 0.87, 0.84), FVector(1.7, 0.08, 0.6), White);
			Add(Under, Skin, Cube, FVector(-0.02, Side * 0.915, 0.86), FVector(4.6, 0.02, 0.13), Red); // the stripe
			for (const double X : { 1.55, -1.5 })
			{
				Add(Under, Cool, Drum, FVector(X, Side * 0.86, 0.5), FVector(0.96, 0.96, 0.14), Black, FRotator(0, 0, 90)); // the arch
				Rod(Under, Hot, FVector(X, Side * 0.68, 0.4), FVector(X, Side * 0.96, 0.4), 0.8, FLinearColor(0.012f, 0.012f, 0.013f));
				Rod(Under, Hot, FVector(X, Side * 0.95, 0.4), FVector(X, Side * 0.975, 0.4), 0.45, Metal);
			}
			Bulb(Under, FVector(2.42, Side * 0.68, 0.86), 0.18, FLinearColor(4, 3.8f, 3.2f));
			UStaticMeshComponent* Tail = Add(Under, Skin, Cube, FVector(-2.44, Side * 0.8, 0.9), FVector(0.03, 0.12, 0.26), Red);
			Glow(Tail, TEXT("Lamp"), FLinearColor(0.7f, 0.01f, 0.005f));
			// Bars from the cab over the bed, and the lamps on the roof
			Rod(Under, Cool, FVector(-0.86, Side * 0.8, 1.1), FVector(-0.86, Side * 0.68, 1.86), 0.06, Black);
			Add(Under, Cool, Cube, FVector(0, Side * 0.36, 1.87), FVector(0.2, 0.42, 0.1), Orange);
		}
		Rod(Under, Cool, FVector(-0.86, -0.68, 1.86), FVector(-0.86, 0.68, 1.86), 0.06, Black);
		Rod(Under, Hot, FVector(-2.2, 0.5, 0.42), FVector(-2.58, 0.5, 0.4), 0.08, Metal); // the exhaust
		Lights.Add(Beam(Under, FVector(2.6, 0, 0.9)));
		Lights.Add(Bulb(Under, FVector(0, 0, 1.92), 0.13, FLinearColor(40, 14, 0.5f)));
	}

	/** Only the light of the sky, as inside a cab: nothing in a cockpit casts a shadow. */
	void Shade(USceneComponent* Under, int32 From)
	{
		TArray<USceneComponent*> All;
		Under->GetChildrenComponents(true, All);
		for (int32 I = From; I < All.Num(); ++I)
		{
			if (UPrimitiveComponent* Part = Cast<UPrimitiveComponent>(All[I]))
			{
				Part->SetLightingChannels(false, false, true);
			}
		}
	}

	USceneComponent* Steering(USceneComponent* Under, const FVector& At, const FVector& Towards, double Wide)
	{
		const auto New = [Under](USceneComponent* On)
		{
			USceneComponent* Made = NewObject<USceneComponent>(Under->GetOwner());
			Made->SetupAttachment(On);
			Made->RegisterComponent();
			return Made;
		};
		USceneComponent* Column = New(Under);
		Column->SetRelativeLocationAndRotation(At * 100, FRotationMatrix::MakeFromZY(Towards, FVector::RightVector).Rotator());
		Rod(Column, Cool, FVector(0, 0, -0.25), FVector::ZeroVector, 0.05, Black);
		USceneComponent* Wheel = New(Column);
		constexpr int32 Pieces = 20;
		for (int32 I = 0; I < Pieces; ++I)
		{
			const FVector A = FRotator(0, 360.0 * I / Pieces, 0).Vector() * Wide / 2, B = FRotator(0, 360.0 * (I + 1) / Pieces, 0).Vector() * Wide / 2;
			Rod(Wheel, Cool, A, B, 0.028, Black);
			Add(Wheel, Cool, Ball, A, FVector(0.028), Black);
		}
		for (const double Angle : { 90.0, 180.0, 270.0 })
		{
			Rod(Wheel, Cool, FVector::ZeroVector, FRotator(0, Angle, 0).Vector() * Wide / 2, 0.024, Metal);
		}
		Add(Wheel, Cool, Drum, FVector::ZeroVector, FVector(0.11, 0.11, 0.03), Black);
		return Wheel;
	}
}

FVector Driven::Eye(FAttitude::EKind Kind)
{
	return Kind == FAttitude::Water ? BoatEye - FVector(0, 0, Deep) : TruckEye;
}

FVector Driven::Panel(FAttitude::EKind Kind)
{
	return Kind == FAttitude::Water ? FVector(0.27, 0, 1.36) - BoatEye : FVector(0.86, 0.14, 1.2) - TruckEye;
}

void Driven::Outside(USceneComponent* Under, FAttitude::EKind Kind, TArray<TObjectPtr<USceneComponent>>& Lights)
{
	if (Kind == FAttitude::Water)
	{
		USceneComponent* Afloat = NewObject<USceneComponent>(Under->GetOwner());
		Afloat->SetupAttachment(Under);
		Afloat->SetRelativeLocation(FVector(0, 0, -100 * Deep));
		Afloat->RegisterComponent();
		Boat(Afloat, Lights);
	}
	else
	{
		Truck(Under, Lights);
	}
}

void Driven::Inside(USceneComponent* Under, FAttitude::EKind Kind, TObjectPtr<USceneComponent>& Wheel)
{
	if (Kind == FAttitude::Water)
	{
		Hull(Under, BoatEye);
		Console(Under, BoatEye);
		Stern(Under, BoatEye);
		Wheel = Steering(Under, FVector(-0.05, 0, 1.14) - BoatEye, FVector(-1, 0, 0.7), 0.38);
		return;
	}
	Bonnet(Under, TruckEye);
	Mirrors(Under, TruckEye);
	TArray<USceneComponent*> Lit;
	Under->GetChildrenComponents(true, Lit);
	const FLinearColor Lining(0.05f, 0.052f, 0.056f), Seat(0.035f, 0.035f, 0.04f);
	const FVector& Eye = TruckEye;
	Prism(Under, Cool, { { 0.62, 0.8 }, { 1.05, 0.8 }, { 1.02, 1.1 }, { 0.72, 1.13 }, { 0.62, 1.05 } }, 0.84, 0.82, Lining, Eye); // the dashboard
	for (const double Side : { -1.0, 1.0 })
	{
		Pipe(Under, Cool, { FVector(1.0, Side * 0.84, 1.12), FVector(0.33, Side * 0.68, 1.79), FVector(-0.5, Side * 0.68, 1.82) }, 0.055, Lining, Eye);
		Rod(Under, Cool, FVector(-0.12, Side * 0.86, 1.1) - Eye, FVector(-0.14, Side * 0.68, 1.8) - Eye, 0.09, Lining); // between the doors
		Rod(Under, Cool, FVector(-0.6, Side * 0.84, 1.1) - Eye, FVector(-0.5, Side * 0.68, 1.8) - Eye, 0.1, Lining);
		Add(Under, Cool, Cube, FVector(0.2, Side * 0.86, 0.84) - Eye, FVector(1.7, 0.07, 0.56), Lining);
		Add(Under, Cool, Cube, FVector(0.02, Side * 0.38, 0.72) - Eye, FVector(0.5, 0.5, 0.16), Seat);
		if (Side < 0) // one's own can't be seen
		{
			Add(Under, Cool, Cube, FVector(-0.25, Side * 0.38, 1.08) - Eye, FVector(0.13, 0.48, 0.66), Seat, FRotator(12, 0, 0));
			Add(Under, Cool, Cube, FVector(-0.34, Side * 0.38, 1.5) - Eye, FVector(0.1, 0.27, 0.17), Seat, FRotator(12, 0, 0));
		}
	}
	// The roof is of glass, so that the driver can see the drones above
	for (const double X : { 0.33, -0.5 })
	{
		Rod(Under, Cool, FVector(X, -0.68, X > 0 ? 1.79 : 1.82) - Eye, FVector(X, 0.68, X > 0 ? 1.79 : 1.82) - Eye, 0.07, Lining);
	}
	Add(Under, Cool, Cube, FVector(-0.62, 0, 0.85) - Eye, FVector(0.05, 1.7, 0.6), Lining);
	Add(Under, Cool, Cube, FVector(0.1, 0, 0.55) - Eye, FVector(1.6, 1.7, 0.04), Black);
	Rod(Under, Cool, FVector(0.3, 0, 0.6) - Eye, FVector(0.33, 0, 0.95) - Eye, 0.025, Metal); // the gear lever
	Add(Under, Cool, Ball, FVector(0.33, 0, 0.97) - Eye, FVector(0.055), Black);
	Rod(Under, Cool, FVector(0.42, 0, 1.76) - Eye, FVector(0.4, 0, 1.7) - Eye, 0.02, Black);
	Add(Under, Cool, Cube, FVector(0.39, 0, 1.67) - Eye, FVector(0.03, 0.24, 0.07), Black); // the mirror
	Wheel = Steering(Under, FVector(0.5, 0.38, 1.02) - Eye, FVector(-1, 0, 0.6), 0.36);
	Shade(Under, Lit.Num());
}
